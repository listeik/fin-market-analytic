package ru.finmarket.analytics.gateway;

import ru.finmarket.analytics.domain.MarketEvent;
import ru.finmarket.analytics.domain.MarketView;
import ru.finmarket.analytics.domain.StockInfo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class DemoMarketFeedGateway implements MarketFeedGateway {

    private final List<StockInfo> stocks;
    private final int depth;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "demo-market-feed");
        thread.setDaemon(true);
        return thread;
    });
    private final Set<String> subscriptions = ConcurrentHashMap.newKeySet();
    private final Map<String, SyntheticState> states = new ConcurrentHashMap<>();
    private volatile Consumer<MarketEvent> listener = ignored -> { };

    public DemoMarketFeedGateway(List<String> watchlist, int depth) {
        this.depth = depth;
        Map<String, StockInfo> catalogue = new LinkedHashMap<>();
        catalogue.put("SBER", stock("SBER", "Сбер Банк", 10));
        catalogue.put("GAZP", stock("GAZP", "Газпром", 10));
        catalogue.put("LKOH", stock("LKOH", "ЛУКОЙЛ", 1));
        catalogue.put("YDEX", stock("YDEX", "Яндекс", 1));
        catalogue.put("ROSN", stock("ROSN", "Роснефть", 1));
        catalogue.put("NVTK", stock("NVTK", "НОВАТЭК", 1));
        catalogue.put("GMKN", stock("GMKN", "Норникель", 1));
        catalogue.put("T", stock("T", "Т-Технологии", 1));
        this.stocks = catalogue.values().stream().toList();

        Map<String, Double> initial = Map.of(
                "SBER", 319.42, "GAZP", 128.64, "LKOH", 6218.0, "YDEX", 4127.5,
                "ROSN", 482.70, "NVTK", 1111.6, "GMKN", 127.44, "T", 3328.0
        );
        this.stocks.forEach(stock -> states.put(stock.ticker(),
                new SyntheticState(stock, initial.get(stock.ticker()), stock.ticker().hashCode())));
        watchlist.stream().filter(catalogue::containsKey).forEach(subscriptions::add);
    }

    private static StockInfo stock(String ticker, String name, int lot) {
        return new StockInfo(ticker, name, "demo-" + ticker, "demo-" + ticker, lot, "rub", "TQBR");
    }

    @Override
    public String mode() {
        return "DEMO";
    }

    @Override
    public void start(Consumer<MarketEvent> listener) {
        this.listener = listener;
        subscriptions.forEach(this::emitHistory);
        scheduler.scheduleAtFixedRate(this::tickAll, 300, 1_000, TimeUnit.MILLISECONDS);
    }

    @Override
    public List<StockInfo> stocks() {
        return stocks;
    }

    @Override
    public void subscribe(StockInfo stock) {
        subscriptions.add(stock.ticker());
        emitHistory(stock.ticker());
    }

    private void emitHistory(String ticker) {
        SyntheticState state = states.get(ticker);
        if (state != null) {
            listener.accept(new MarketEvent.History(ticker, Instant.now(), "1m", state.history()));
        }
    }

    private void tickAll() {
        subscriptions.forEach(ticker -> {
            SyntheticState state = states.get(ticker);
            if (state != null) {
                state.tick(listener, depth);
            }
        });
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }

    private static final class SyntheticState {
        private final StockInfo stock;
        private final SplittableRandom random;
        private double price;
        private Instant candleMinute;
        private double candleOpen;
        private double candleHigh;
        private double candleLow;
        private long candleBuy;
        private long candleSell;

        private SyntheticState(StockInfo stock, double initialPrice, long seed) {
            this.stock = stock;
            this.price = initialPrice;
            this.random = new SplittableRandom(seed);
        }

        private synchronized List<MarketView.CandlePoint> history() {
            List<MarketView.CandlePoint> result = new ArrayList<>();
            Instant start = Instant.now().truncatedTo(ChronoUnit.MINUTES).minus(119, ChronoUnit.MINUTES);
            double previous = price * 0.992;
            for (int i = 0; i < 120; i++) {
                double open = previous;
                double close = Math.max(0.01, open + random.nextDouble(-0.0018, 0.0018) * price);
                double high = Math.max(open, close) + random.nextDouble(0, 0.0008) * price;
                double low = Math.min(open, close) - random.nextDouble(0, 0.0008) * price;
                long buy = random.nextLong(200, 2_500);
                long sell = random.nextLong(200, 2_500);
                result.add(candle(start.plus(i, ChronoUnit.MINUTES), open, high, low, close, buy, sell));
                previous = close;
            }
            price = previous;
            return result;
        }

        private synchronized void tick(Consumer<MarketEvent> listener, int depth) {
            Instant now = Instant.now();
            price = Math.max(0.01, price + random.nextDouble(-0.0007, 0.0007) * price);
            BigDecimal last = decimal(price);
            listener.accept(new MarketEvent.Price(stock.ticker(), now, last));

            double tick = price >= 1_000 ? 0.5 : price >= 100 ? 0.01 : 0.001;
            List<MarketView.OrderLevel> bids = new ArrayList<>();
            List<MarketView.OrderLevel> asks = new ArrayList<>();
            for (int i = 1; i <= depth; i++) {
                long bidLots = random.nextLong(80, 1_700);
                long askLots = random.nextLong(80, 1_700);
                bids.add(level(price - tick * i, bidLots));
                asks.add(level(price + tick * i, askLots));
            }
            listener.accept(new MarketEvent.Book(stock.ticker(), now, bids, asks, true));

            boolean buy = random.nextBoolean();
            long lots = random.nextLong(1, 180);
            MarketView.TradeTick trade = new MarketView.TradeTick(
                    now, last, lots, lots * stock.lot(),
                    buy ? MarketView.TradeTick.Side.BUY : MarketView.TradeTick.Side.SELL
            );
            listener.accept(new MarketEvent.Trade(stock.ticker(), now, trade));
            updateCandle(now, buy, lots, listener);
        }

        private void updateCandle(Instant now, boolean buy, long lots, Consumer<MarketEvent> listener) {
            Instant minute = now.truncatedTo(ChronoUnit.MINUTES);
            if (!minute.equals(candleMinute)) {
                candleMinute = minute;
                candleOpen = price;
                candleHigh = price;
                candleLow = price;
                candleBuy = 0;
                candleSell = 0;
            }
            candleHigh = Math.max(candleHigh, price);
            candleLow = Math.min(candleLow, price);
            if (buy) {
                candleBuy += lots;
            } else {
                candleSell += lots;
            }
            MarketView.CandlePoint candle = candle(
                    minute, candleOpen, candleHigh, candleLow, price, candleBuy, candleSell
            );
            listener.accept(new MarketEvent.Candle(stock.ticker(), now, "1m", candle));
        }

        private MarketView.OrderLevel level(double levelPrice, long lots) {
            return new MarketView.OrderLevel(decimal(levelPrice), lots, lots * stock.lot());
        }

        private static MarketView.CandlePoint candle(
                Instant time, double open, double high, double low, double close, long buy, long sell
        ) {
            return new MarketView.CandlePoint(
                    time, decimal(open), decimal(high), decimal(low), decimal(close), buy + sell, buy, sell
            );
        }

        private static BigDecimal decimal(double value) {
            return BigDecimal.valueOf(value).setScale(value >= 1_000 ? 2 : 3, RoundingMode.HALF_UP)
                    .stripTrailingZeros();
        }
    }
}
