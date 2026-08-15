package ru.finmarket.analytics.service;

import org.springframework.stereotype.Component;
import ru.finmarket.analytics.domain.MarketEvent;
import ru.finmarket.analytics.domain.MarketView;
import ru.finmarket.analytics.domain.StockInfo;
import ru.finmarket.analytics.domain.StoredMarketState;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class MarketStore {

    private static final int CANDLE_LIMIT = 180;
    private static final int TRADE_LIMIT = 80;
    private final Map<String, StockState> states = new ConcurrentHashMap<>();

    public void register(List<StockInfo> stocks) {
        stocks.forEach(stock -> states.computeIfAbsent(stock.ticker(), ignored -> new StockState(stock)));
    }

    public Optional<MarketView> get(String ticker, String mode) {
        StockState state = states.get(ticker.toUpperCase());
        return state == null ? Optional.empty() : Optional.of(state.snapshot(mode));
    }

    public void accept(MarketEvent event) {
        StockState state = states.get(event.ticker().toUpperCase());
        if (state != null) {
            state.accept(event);
        }
    }

    public void restore(String ticker, StoredMarketState restored) {
        StockState state = states.get(ticker.toUpperCase());
        if (state != null) {
            state.restore(restored);
        }
    }

    private static final class StockState {
        private final StockInfo stock;
        private final ArrayDeque<MarketView.CandlePoint> candles = new ArrayDeque<>();
        private final ArrayDeque<MarketView.TradeTick> trades = new ArrayDeque<>();
        private BigDecimal lastPrice;
        private List<MarketView.OrderLevel> bids = List.of();
        private List<MarketView.OrderLevel> asks = List.of();
        private boolean bookConsistent;
        private long buyVolume;
        private long sellVolume;
        private Instant updatedAt;

        private StockState(StockInfo stock) {
            this.stock = stock;
        }

        private synchronized void accept(MarketEvent event) {
            updatedAt = event.time();
            if (event instanceof MarketEvent.Price price) {
                lastPrice = price.value();
            } else if (event instanceof MarketEvent.Book book) {
                bids = List.copyOf(book.bids());
                asks = List.copyOf(book.asks());
                bookConsistent = book.consistent();
            } else if (event instanceof MarketEvent.Trade trade) {
                MarketView.TradeTick tick = trade.tick();
                lastPrice = tick.price();
                if (tick.side() == MarketView.TradeTick.Side.BUY) {
                    buyVolume += tick.quantityLots();
                } else {
                    sellVolume += tick.quantityLots();
                }
                appendBounded(trades, tick, TRADE_LIMIT);
            } else if (event instanceof MarketEvent.Candle candle) {
                upsertCandle(candle.candle());
                lastPrice = candle.candle().close();
            } else if (event instanceof MarketEvent.History history) {
                candles.clear();
                history.candles().stream()
                        .sorted(Comparator.comparing(MarketView.CandlePoint::time))
                        .skip(Math.max(0, history.candles().size() - CANDLE_LIMIT))
                        .forEach(candles::addLast);
                if (!candles.isEmpty()) {
                    lastPrice = candles.getLast().close();
                }
            }
        }

        private synchronized void restore(StoredMarketState restored) {
            candles.clear();
            restored.candles().stream()
                    .sorted(Comparator.comparing(MarketView.CandlePoint::time))
                    .skip(Math.max(0, restored.candles().size() - CANDLE_LIMIT))
                    .forEach(candles::addLast);

            trades.clear();
            restored.trades().stream()
                    .sorted(Comparator.comparing(MarketView.TradeTick::time))
                    .skip(Math.max(0, restored.trades().size() - TRADE_LIMIT))
                    .forEach(trades::addLast);

            lastPrice = restored.lastPrice();
            bids = List.copyOf(restored.orderBook().bids());
            asks = List.copyOf(restored.orderBook().asks());
            bookConsistent = restored.orderBook().consistent();
            buyVolume = restored.buyVolumeLots();
            sellVolume = restored.sellVolumeLots();
            updatedAt = restored.updatedAt();
        }

        private void upsertCandle(MarketView.CandlePoint candle) {
            if (!candles.isEmpty() && candles.getLast().time().equals(candle.time())) {
                candles.removeLast();
            }
            appendBounded(candles, candle, CANDLE_LIMIT);
        }

        private synchronized MarketView snapshot(String mode) {
            MarketView.Metrics metrics = MarketAnalytics.calculate(bids, asks, buyVolume, sellVolume);
            boolean connected = updatedAt != null
                    && Duration.between(updatedAt, Instant.now()).abs().compareTo(Duration.ofSeconds(30)) < 0;
            return new MarketView(
                    stock,
                    mode,
                    connected,
                    lastPrice,
                    metrics,
                    List.copyOf(new ArrayList<>(candles)),
                    new MarketView.OrderBookView(bids, asks, bookConsistent),
                    List.copyOf(new ArrayList<>(trades).reversed()),
                    updatedAt
            );
        }

        private static <T> void appendBounded(ArrayDeque<T> deque, T item, int maxSize) {
            while (deque.size() >= maxSize) {
                deque.removeFirst();
            }
            deque.addLast(item);
        }
    }
}
