package ru.finmarket.analytics.gateway;

import com.google.protobuf.Timestamp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.finmarket.analytics.config.TInvestProperties;
import ru.finmarket.analytics.domain.MarketEvent;
import ru.finmarket.analytics.domain.MarketView;
import ru.finmarket.analytics.domain.StockInfo;
import ru.tinkoff.piapi.contract.v1.CandleInterval;
import ru.tinkoff.piapi.contract.v1.GetCandlesRequest;
import ru.tinkoff.piapi.contract.v1.InstrumentsRequest;
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc;
import ru.tinkoff.piapi.contract.v1.MarketDataServiceGrpc;
import ru.tinkoff.piapi.contract.v1.OrderBookType;
import ru.tinkoff.piapi.contract.v1.SubscriptionInterval;
import ru.tinkoff.piapi.contract.v1.TradeDirection;
import ru.tinkoff.piapi.contract.v1.TradeSourceType;
import ru.ttech.piapi.core.connector.ConnectorConfiguration;
import ru.ttech.piapi.core.connector.ServiceStubFactory;
import ru.ttech.piapi.core.connector.streaming.StreamManagerFactory;
import ru.ttech.piapi.core.connector.streaming.StreamServiceStubFactory;
import ru.ttech.piapi.core.helpers.NumberMapper;
import ru.ttech.piapi.core.impl.marketdata.MarketDataStreamManager;
import ru.ttech.piapi.core.impl.marketdata.subscription.CandleSubscriptionSpec;
import ru.ttech.piapi.core.impl.marketdata.subscription.Instrument;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class LiveTInvestGateway implements MarketFeedGateway {

    private static final Logger log = LoggerFactory.getLogger(LiveTInvestGateway.class);

    private final TInvestProperties properties;
    private final Set<String> subscriptions = ConcurrentHashMap.newKeySet();
    private volatile Consumer<MarketEvent> listener = ignored -> { };
    private List<StockInfo> stocks = List.of();
    private Map<String, StockInfo> byUid = Map.of();
    private ServiceStubFactory serviceFactory;
    private MarketDataStreamManager streamManager;
    private ExecutorService streamExecutor;
    private ScheduledExecutorService streamScheduler;

    public LiveTInvestGateway(TInvestProperties properties) {
        this.properties = properties;
    }

    @Override
    public String mode() {
        return "LIVE";
    }

    @Override
    public void start(Consumer<MarketEvent> listener) {
        this.listener = listener;
        Properties sdkProperties = new Properties();
        sdkProperties.setProperty("token", properties.token());
        sdkProperties.setProperty("app.name", "fin-market-analytic");
        ConnectorConfiguration connector = ConnectorConfiguration.loadFromProperties(sdkProperties);
        serviceFactory = ServiceStubFactory.create(connector);

        var instrumentsService = serviceFactory.newSyncService(InstrumentsServiceGrpc::newBlockingStub);
        var shares = instrumentsService.callSyncMethod(
                stub -> stub.shares(InstrumentsRequest.getDefaultInstance())
        ).getInstrumentsList();
        stocks = shares.stream()
                .filter(share -> "rub".equalsIgnoreCase(share.getCurrency()))
                .filter(share -> "TQBR".equalsIgnoreCase(share.getClassCode()))
                .filter(share -> !share.getTicker().isBlank())
                .map(share -> new StockInfo(
                        share.getTicker(), share.getName(), share.getUid(), share.getFigi(),
                        share.getLot(), share.getCurrency(), share.getClassCode()
                ))
                .sorted(Comparator.comparing(StockInfo::ticker))
                .toList();
        byUid = stocks.stream().collect(Collectors.toUnmodifiableMap(StockInfo::uid, stock -> stock));

        StreamServiceStubFactory streamFactory = StreamServiceStubFactory.create(serviceFactory);
        StreamManagerFactory managerFactory = StreamManagerFactory.create(streamFactory);
        streamExecutor = Executors.newCachedThreadPool();
        streamScheduler = Executors.newScheduledThreadPool(2);
        streamManager = managerFactory.newMarketDataStreamManager(streamExecutor, streamScheduler);
        streamManager.start();
    }

    @Override
    public List<StockInfo> stocks() {
        return stocks;
    }

    @Override
    public void subscribe(StockInfo stock) {
        if (!subscriptions.add(stock.ticker())) {
            return;
        }
        if (subscriptions.size() > properties.maxSubscriptions()) {
            subscriptions.remove(stock.ticker());
            throw new IllegalStateException("Достигнут лимит подписок: " + properties.maxSubscriptions());
        }

        try {
            loadHistory(stock);
        } catch (RuntimeException exception) {
            log.warn("Не удалось загрузить историю для {}. Потоковые данные продолжат работать", stock.ticker(), exception);
        }

        try {
            streamManager.subscribeLastPrices(
                    Set.of(new Instrument(stock.uid())),
                    value -> listener.accept(new MarketEvent.Price(
                            ticker(value.getInstrumentUid(), value.getTicker()), utc(value.getTime()), value.getPrice()
                    ))
            );
            streamManager.subscribeOrderBooks(
                    Set.of(new Instrument(stock.uid(), properties.orderBookDepth(), OrderBookType.ORDERBOOK_TYPE_EXCHANGE)),
                    book -> {
                        StockInfo instrument = stock(book.getInstrumentUid());
                        var bids = book.getBids().stream().map(level -> new MarketView.OrderLevel(
                                level.getPrice(), level.getQuantity(), level.getQuantity() * instrument.lot()
                        )).toList();
                        var asks = book.getAsks().stream().map(level -> new MarketView.OrderLevel(
                                level.getPrice(), level.getQuantity(), level.getQuantity() * instrument.lot()
                        )).toList();
                        listener.accept(new MarketEvent.Book(
                                instrument.ticker(), utc(book.getTime()), bids, asks, book.isConsistent()
                        ));
                    }
            );
            streamManager.subscribeTrades(
                    Set.of(new Instrument(stock.uid())), TradeSourceType.TRADE_SOURCE_ALL, false,
                    trade -> {
                        StockInfo instrument = stock(trade.getInstrumentUid());
                        Instant time = utc(trade.getTime());
                        MarketView.TradeTick tick = new MarketView.TradeTick(
                                time, trade.getPrice(), trade.getQuantity(), trade.getQuantity() * instrument.lot(),
                                trade.getDirection() == TradeDirection.TRADE_DIRECTION_BUY
                                        ? MarketView.TradeTick.Side.BUY : MarketView.TradeTick.Side.SELL
                        );
                        listener.accept(new MarketEvent.Trade(instrument.ticker(), time, tick));
                    },
                    ignored -> { }
            );
            streamManager.subscribeCandles(
                    Set.of(new Instrument(stock.uid(), SubscriptionInterval.SUBSCRIPTION_INTERVAL_ONE_MINUTE)),
                    new CandleSubscriptionSpec(GetCandlesRequest.CandleSource.CANDLE_SOURCE_EXCHANGE, false),
                    candle -> {
                        StockInfo instrument = stock(candle.getInstrumentUid());
                        Instant time = utc(candle.getTime());
                        listener.accept(new MarketEvent.Candle(
                                instrument.ticker(), Instant.now(), "1m", new MarketView.CandlePoint(
                                time, candle.getOpen(), candle.getHigh(), candle.getLow(), candle.getClose(),
                                candle.getVolume(), candle.getVolumeBuy(), candle.getVolumeSell()
                        )));
                    }
            );
        } catch (RuntimeException exception) {
            subscriptions.remove(stock.ticker());
            throw exception;
        }
    }

    private void loadHistory(StockInfo stock) {
        var service = serviceFactory.newSyncService(MarketDataServiceGrpc::newBlockingStub);
        Instant to = Instant.now();
        Instant from = to.minus(7, ChronoUnit.DAYS);
        GetCandlesRequest request = GetCandlesRequest.newBuilder()
                .setInstrumentId(stock.uid())
                .setFrom(timestamp(from))
                .setTo(timestamp(to))
                .setInterval(CandleInterval.CANDLE_INTERVAL_5_MIN)
                .setCandleSourceType(GetCandlesRequest.CandleSource.CANDLE_SOURCE_EXCHANGE)
                .build();
        var candles = service.callSyncMethod(stub -> stub.getCandles(request)).getCandlesList().stream()
                .map(candle -> new MarketView.CandlePoint(
                        instant(candle.getTime()),
                        NumberMapper.quotationToBigDecimal(candle.getOpen()),
                        NumberMapper.quotationToBigDecimal(candle.getHigh()),
                        NumberMapper.quotationToBigDecimal(candle.getLow()),
                        NumberMapper.quotationToBigDecimal(candle.getClose()),
                        candle.getVolume(), candle.getVolumeBuy(), candle.getVolumeSell()
                ))
                .toList();
        listener.accept(new MarketEvent.History(stock.ticker(), Instant.now(), "5m", candles));
    }

    private StockInfo stock(String uid) {
        StockInfo stock = byUid.get(uid);
        if (stock == null) {
            throw new IllegalArgumentException("Неизвестный UID инструмента: " + uid);
        }
        return stock;
    }

    private String ticker(String uid, String responseTicker) {
        return responseTicker == null || responseTicker.isBlank() ? stock(uid).ticker() : responseTicker;
    }

    private static Instant utc(LocalDateTime time) {
        return time.toInstant(ZoneOffset.UTC);
    }

    private static Timestamp timestamp(Instant instant) {
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }

    private static Instant instant(Timestamp timestamp) {
        return Instant.ofEpochSecond(timestamp.getSeconds(), timestamp.getNanos());
    }

    @Override
    public void close() {
        if (streamManager != null) {
            streamManager.shutdown();
        }
        if (streamExecutor != null) {
            streamExecutor.shutdownNow();
        }
        if (streamScheduler != null) {
            streamScheduler.shutdownNow();
        }
        if (serviceFactory != null) {
            serviceFactory.getChannel().shutdownNow();
        }
    }
}
