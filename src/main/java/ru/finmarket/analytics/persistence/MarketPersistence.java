package ru.finmarket.analytics.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import ru.finmarket.analytics.config.StorageProperties;
import ru.finmarket.analytics.domain.MarketEvent;
import ru.finmarket.analytics.domain.MarketView;
import ru.finmarket.analytics.domain.StockInfo;
import ru.finmarket.analytics.domain.StoredMarketState;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class MarketPersistence {

    private static final Logger log = LoggerFactory.getLogger(MarketPersistence.class);

    private static final String UPSERT_INSTRUMENT = """
            INSERT INTO instruments (uid, ticker, name, figi, lot, currency, class_code, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
            ON CONFLICT (uid) DO UPDATE SET
                ticker = EXCLUDED.ticker,
                name = EXCLUDED.name,
                figi = EXCLUDED.figi,
                lot = EXCLUDED.lot,
                currency = EXCLUDED.currency,
                class_code = EXCLUDED.class_code,
                updated_at = CURRENT_TIMESTAMP
            """;

    private static final String UPSERT_CANDLE = """
            INSERT INTO candles (
                instrument_uid, interval_code, candle_time, open_price, high_price, low_price,
                close_price, volume_lots, buy_volume_lots, sell_volume_lots, received_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (instrument_uid, interval_code, candle_time) DO UPDATE SET
                open_price = EXCLUDED.open_price,
                high_price = EXCLUDED.high_price,
                low_price = EXCLUDED.low_price,
                close_price = EXCLUDED.close_price,
                volume_lots = EXCLUDED.volume_lots,
                buy_volume_lots = EXCLUDED.buy_volume_lots,
                sell_volume_lots = EXCLUDED.sell_volume_lots,
                received_at = EXCLUDED.received_at
            """;

    private static final String INSERT_TRADE = """
            INSERT INTO trades (
                instrument_uid, trade_time, received_at, price, quantity_lots, quantity_shares, side
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String INSERT_BOOK = """
            INSERT INTO order_book_snapshots (
                instrument_uid, book_time, received_at, depth, consistent, bids, asks
            ) VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb))
            """;

    private static final String INSERT_METRICS = """
            INSERT INTO market_metrics (
                instrument_uid, measured_at, last_price, best_bid, best_ask, spread, microprice,
                imbalance, bid_volume_lots, ask_volume_lots, buy_volume_lots, sell_volume_lots, cvd_lots
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final StorageProperties properties;
    private final BlockingQueue<WriteCommand> queue;
    private final Map<String, Instant> lastMetricQueuedAt = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastBookQueuedAt = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastCandleQueuedAt = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicLong droppedWrites = new AtomicLong();
    private volatile Instant lastSuccessfulFlush;
    private volatile String lastError;
    private Thread writerThread;

    public MarketPersistence(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            StorageProperties properties
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.queue = new ArrayBlockingQueue<>(properties.queueCapacity());
    }

    @PostConstruct
    void startWriter() {
        running.set(true);
        writerThread = Thread.ofPlatform()
                .name("market-database-writer")
                .daemon(true)
                .start(this::writerLoop);
    }

    public void registerInstruments(List<StockInfo> instruments) {
        jdbcTemplate.batchUpdate(UPSERT_INSTRUMENT, instruments, properties.batchSize(), (statement, stock) -> {
            statement.setString(1, stock.uid());
            statement.setString(2, stock.ticker());
            statement.setString(3, stock.name());
            statement.setString(4, stock.figi());
            statement.setInt(5, stock.lot());
            statement.setString(6, stock.currency());
            statement.setString(7, stock.classCode());
        });
        lastSuccessfulFlush = Instant.now();
        lastError = null;
    }

    public Optional<StoredMarketState> loadState(String instrumentUid) {
        Optional<StoredMetrics> storedMetrics = loadMetrics(instrumentUid);
        List<MarketView.CandlePoint> candles = loadCandles(instrumentUid);
        List<MarketView.TradeTick> trades = loadTrades(instrumentUid);
        Optional<StoredBook> storedBook = loadOrderBook(instrumentUid);

        if (storedMetrics.isEmpty() && candles.isEmpty() && trades.isEmpty() && storedBook.isEmpty()) {
            return Optional.empty();
        }

        BigDecimal lastPrice = storedMetrics.map(StoredMetrics::lastPrice)
                .orElseGet(() -> latestPrice(candles, trades));
        long buyVolume = storedMetrics.map(StoredMetrics::buyVolumeLots)
                .orElseGet(() -> volume(trades, MarketView.TradeTick.Side.BUY));
        long sellVolume = storedMetrics.map(StoredMetrics::sellVolumeLots)
                .orElseGet(() -> volume(trades, MarketView.TradeTick.Side.SELL));
        MarketView.OrderBookView orderBook = storedBook
                .map(book -> new MarketView.OrderBookView(book.bids(), book.asks(), book.consistent()))
                .orElseGet(() -> new MarketView.OrderBookView(List.of(), List.of(), false));
        Instant updatedAt = latestInstant(
                storedMetrics.map(StoredMetrics::measuredAt).orElse(null),
                storedBook.map(StoredBook::receivedAt).orElse(null),
                candles.isEmpty() ? null : candles.getLast().time(),
                trades.isEmpty() ? null : trades.getLast().time()
        );

        return Optional.of(new StoredMarketState(
                lastPrice, candles, orderBook, trades, buyVolume, sellVolume, updatedAt
        ));
    }

    private Optional<StoredMetrics> loadMetrics(String instrumentUid) {
        return jdbcTemplate.query("""
                        SELECT last_price, buy_volume_lots, sell_volume_lots, measured_at
                        FROM market_metrics
                        WHERE instrument_uid = ?
                        ORDER BY measured_at DESC, id DESC
                        LIMIT 1
                        """,
                (result, row) -> new StoredMetrics(
                        result.getBigDecimal("last_price"),
                        result.getLong("buy_volume_lots"),
                        result.getLong("sell_volume_lots"),
                        result.getTimestamp("measured_at").toInstant()
                ),
                instrumentUid
        ).stream().findFirst();
    }

    private List<MarketView.CandlePoint> loadCandles(String instrumentUid) {
        Optional<String> interval = jdbcTemplate.query("""
                        SELECT interval_code
                        FROM candles
                        WHERE instrument_uid = ?
                        GROUP BY interval_code
                        ORDER BY max(candle_time) DESC, count(*) DESC
                        LIMIT 1
                        """,
                (result, row) -> result.getString("interval_code"),
                instrumentUid
        ).stream().findFirst();
        if (interval.isEmpty()) {
            return List.of();
        }

        return jdbcTemplate.query("""
                        SELECT candle_time, open_price, high_price, low_price, close_price,
                               volume_lots, buy_volume_lots, sell_volume_lots
                        FROM (
                            SELECT candle_time, open_price, high_price, low_price, close_price,
                                   volume_lots, buy_volume_lots, sell_volume_lots
                            FROM candles
                            WHERE instrument_uid = ? AND interval_code = ?
                            ORDER BY candle_time DESC
                            LIMIT 180
                        ) recent
                        ORDER BY candle_time
                        """,
                (result, row) -> new MarketView.CandlePoint(
                        result.getTimestamp("candle_time").toInstant(),
                        result.getBigDecimal("open_price"),
                        result.getBigDecimal("high_price"),
                        result.getBigDecimal("low_price"),
                        result.getBigDecimal("close_price"),
                        result.getLong("volume_lots"),
                        result.getLong("buy_volume_lots"),
                        result.getLong("sell_volume_lots")
                ),
                instrumentUid,
                interval.get()
        );
    }

    private List<MarketView.TradeTick> loadTrades(String instrumentUid) {
        List<MarketView.TradeTick> descending = jdbcTemplate.query("""
                        SELECT trade_time, price, quantity_lots, quantity_shares, side
                        FROM trades
                        WHERE instrument_uid = ?
                        ORDER BY trade_time DESC, id DESC
                        LIMIT 80
                        """,
                (result, row) -> new MarketView.TradeTick(
                        result.getTimestamp("trade_time").toInstant(),
                        result.getBigDecimal("price"),
                        result.getLong("quantity_lots"),
                        result.getLong("quantity_shares"),
                        MarketView.TradeTick.Side.valueOf(result.getString("side"))
                ),
                instrumentUid
        );
        return descending.reversed();
    }

    private Optional<StoredBook> loadOrderBook(String instrumentUid) {
        return jdbcTemplate.query("""
                        SELECT received_at, consistent, bids::text AS bids, asks::text AS asks
                        FROM order_book_snapshots
                        WHERE instrument_uid = ?
                        ORDER BY book_time DESC, id DESC
                        LIMIT 1
                        """,
                (result, row) -> new StoredBook(
                        result.getTimestamp("received_at").toInstant(),
                        result.getBoolean("consistent"),
                        readOrderLevels(result.getString("bids")),
                        readOrderLevels(result.getString("asks"))
                ),
                instrumentUid
        ).stream().findFirst();
    }

    private List<MarketView.OrderLevel> readOrderLevels(String json) {
        try {
            var type = objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, MarketView.OrderLevel.class);
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Не удалось прочитать сохранённый стакан", exception);
        }
    }

    private static BigDecimal latestPrice(
            List<MarketView.CandlePoint> candles,
            List<MarketView.TradeTick> trades
    ) {
        if (!trades.isEmpty() && (candles.isEmpty()
                || !trades.getLast().time().isBefore(candles.getLast().time()))) {
            return trades.getLast().price();
        }
        return candles.isEmpty() ? null : candles.getLast().close();
    }

    private static long volume(List<MarketView.TradeTick> trades, MarketView.TradeTick.Side side) {
        return trades.stream()
                .filter(trade -> trade.side() == side)
                .mapToLong(MarketView.TradeTick::quantityLots)
                .sum();
    }

    private static Instant latestInstant(Instant... values) {
        Instant latest = null;
        for (Instant value : values) {
            if (value != null && (latest == null || value.isAfter(latest))) {
                latest = value;
            }
        }
        return latest;
    }

    public void accept(MarketEvent event, MarketView view) {
        String instrumentUid = view.instrument().uid();
        Instant receivedAt = Instant.now();

        if (event instanceof MarketEvent.History history) {
            enqueue(new CandlesWrite(instrumentUid, history.intervalCode(), receivedAt, history.candles()));
        } else if (event instanceof MarketEvent.Candle candle
                && shouldSample(lastCandleQueuedAt, candle.ticker(), receivedAt, properties.metricsSampleInterval())) {
            enqueue(new CandlesWrite(instrumentUid, candle.intervalCode(), receivedAt, List.of(candle.candle())));
        } else if (event instanceof MarketEvent.Trade trade) {
            enqueue(new TradeWrite(instrumentUid, receivedAt, trade.tick()));
        } else if (event instanceof MarketEvent.Book book
                && shouldSample(lastBookQueuedAt, book.ticker(), receivedAt, properties.orderBookSampleInterval())) {
            enqueue(bookWrite(instrumentUid, receivedAt, book));
        }

        if (shouldSample(lastMetricQueuedAt, event.ticker(), receivedAt, properties.metricsSampleInterval())) {
            enqueue(new MetricsWrite(instrumentUid, receivedAt, view.lastPrice(), view.metrics()));
        }
    }

    public Status status() {
        return new Status(queue.size(), droppedWrites.get(), lastSuccessfulFlush, lastError);
    }

    private BookWrite bookWrite(String instrumentUid, Instant receivedAt, MarketEvent.Book book) {
        try {
            return new BookWrite(
                    instrumentUid,
                    book.time(),
                    receivedAt,
                    Math.max(book.bids().size(), book.asks().size()),
                    book.consistent(),
                    objectMapper.writeValueAsString(book.bids()),
                    objectMapper.writeValueAsString(book.asks())
            );
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Не удалось сериализовать снимок стакана", exception);
        }
    }

    private boolean shouldSample(
            Map<String, Instant> samples,
            String ticker,
            Instant eventTime,
            Duration interval
    ) {
        AtomicBoolean accepted = new AtomicBoolean();
        samples.compute(ticker, (ignored, previous) -> {
            if (previous == null || !eventTime.isBefore(previous.plus(interval))) {
                accepted.set(true);
                return eventTime;
            }
            return previous;
        });
        return accepted.get();
    }

    private void enqueue(WriteCommand command) {
        if (queue.offer(command)) {
            return;
        }
        long dropped = droppedWrites.incrementAndGet();
        if (dropped == 1 || dropped % 1_000 == 0) {
            log.warn("Очередь записи в PostgreSQL заполнена. Пропущено команд: {}", dropped);
        }
    }

    private void writerLoop() {
        List<WriteCommand> batch = new ArrayList<>(properties.batchSize());
        while (running.get() || !queue.isEmpty() || !batch.isEmpty()) {
            try {
                if (batch.isEmpty()) {
                    WriteCommand first = queue.poll(properties.flushInterval().toMillis(), TimeUnit.MILLISECONDS);
                    if (first != null) {
                        batch.add(first);
                        queue.drainTo(batch, properties.batchSize() - 1);
                    }
                }
                if (!batch.isEmpty()) {
                    transactionTemplate.executeWithoutResult(ignored -> persist(batch));
                    batch.clear();
                    lastSuccessfulFlush = Instant.now();
                    lastError = null;
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                if (!running.get()) {
                    break;
                }
            } catch (RuntimeException exception) {
                lastError = rootMessage(exception);
                log.error("Не удалось записать пакет рыночных данных в PostgreSQL; повторим попытку", exception);
                if (!running.get()) {
                    break;
                }
                try {
                    TimeUnit.SECONDS.sleep(1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void persist(List<WriteCommand> commands) {
        List<CandleRow> candles = new ArrayList<>();
        List<TradeWrite> trades = new ArrayList<>();
        List<BookWrite> books = new ArrayList<>();
        List<MetricsWrite> metrics = new ArrayList<>();

        for (WriteCommand command : commands) {
            if (command instanceof CandlesWrite write) {
                write.candles().forEach(candle -> candles.add(
                        new CandleRow(write.instrumentUid(), write.intervalCode(), write.receivedAt(), candle)
                ));
            } else if (command instanceof TradeWrite write) {
                trades.add(write);
            } else if (command instanceof BookWrite write) {
                books.add(write);
            } else if (command instanceof MetricsWrite write) {
                metrics.add(write);
            }
        }

        writeCandles(candles);
        writeTrades(trades);
        writeBooks(books);
        writeMetrics(metrics);
    }

    private void writeCandles(List<CandleRow> rows) {
        jdbcTemplate.batchUpdate(UPSERT_CANDLE, rows, properties.batchSize(), (statement, row) -> {
            MarketView.CandlePoint candle = row.candle();
            statement.setString(1, row.instrumentUid());
            statement.setString(2, row.intervalCode());
            setInstant(statement, 3, candle.time());
            statement.setBigDecimal(4, candle.open());
            statement.setBigDecimal(5, candle.high());
            statement.setBigDecimal(6, candle.low());
            statement.setBigDecimal(7, candle.close());
            statement.setLong(8, candle.volumeLots());
            statement.setLong(9, candle.buyVolumeLots());
            statement.setLong(10, candle.sellVolumeLots());
            setInstant(statement, 11, row.receivedAt());
        });
    }

    private void writeTrades(List<TradeWrite> rows) {
        jdbcTemplate.batchUpdate(INSERT_TRADE, rows, properties.batchSize(), (statement, row) -> {
            statement.setString(1, row.instrumentUid());
            setInstant(statement, 2, row.trade().time());
            setInstant(statement, 3, row.receivedAt());
            statement.setBigDecimal(4, row.trade().price());
            statement.setLong(5, row.trade().quantityLots());
            statement.setLong(6, row.trade().quantityShares());
            statement.setString(7, row.trade().side().name());
        });
    }

    private void writeBooks(List<BookWrite> rows) {
        jdbcTemplate.batchUpdate(INSERT_BOOK, rows, properties.batchSize(), (statement, row) -> {
            statement.setString(1, row.instrumentUid());
            setInstant(statement, 2, row.bookTime());
            setInstant(statement, 3, row.receivedAt());
            statement.setInt(4, row.depth());
            statement.setBoolean(5, row.consistent());
            statement.setString(6, row.bidsJson());
            statement.setString(7, row.asksJson());
        });
    }

    private void writeMetrics(List<MetricsWrite> rows) {
        jdbcTemplate.batchUpdate(INSERT_METRICS, rows, properties.batchSize(), (statement, row) -> {
            MarketView.Metrics metrics = row.metrics();
            statement.setString(1, row.instrumentUid());
            setInstant(statement, 2, row.measuredAt());
            statement.setBigDecimal(3, row.lastPrice());
            statement.setBigDecimal(4, metrics.bestBid());
            statement.setBigDecimal(5, metrics.bestAsk());
            statement.setBigDecimal(6, metrics.spread());
            statement.setBigDecimal(7, metrics.microprice());
            statement.setDouble(8, metrics.imbalance());
            statement.setLong(9, metrics.bidVolumeLots());
            statement.setLong(10, metrics.askVolumeLots());
            statement.setLong(11, metrics.buyVolumeLots());
            statement.setLong(12, metrics.sellVolumeLots());
            statement.setLong(13, metrics.cvdLots());
        });
    }

    private static void setInstant(PreparedStatement statement, int index, Instant value) throws SQLException {
        statement.setTimestamp(index, Timestamp.from(value));
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    @PreDestroy
    void stopWriter() {
        running.set(false);
        if (writerThread == null) {
            return;
        }
        try {
            writerThread.join(Duration.ofSeconds(10).toMillis());
            if (writerThread.isAlive()) {
                writerThread.interrupt();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        if (!queue.isEmpty()) {
            log.warn("При остановке осталось {} несохранённых команд", queue.size());
        }
    }

    public record Status(
            int queuedWrites,
            long droppedWrites,
            Instant lastSuccessfulFlush,
            String lastError
    ) {
    }

    private sealed interface WriteCommand permits CandlesWrite, TradeWrite, BookWrite, MetricsWrite {
    }

    private record CandlesWrite(
            String instrumentUid,
            String intervalCode,
            Instant receivedAt,
            List<MarketView.CandlePoint> candles
    ) implements WriteCommand {
        private CandlesWrite {
            candles = List.copyOf(candles);
        }
    }

    private record TradeWrite(
            String instrumentUid,
            Instant receivedAt,
            MarketView.TradeTick trade
    ) implements WriteCommand {
    }

    private record BookWrite(
            String instrumentUid,
            Instant bookTime,
            Instant receivedAt,
            int depth,
            boolean consistent,
            String bidsJson,
            String asksJson
    ) implements WriteCommand {
    }

    private record MetricsWrite(
            String instrumentUid,
            Instant measuredAt,
            BigDecimal lastPrice,
            MarketView.Metrics metrics
    ) implements WriteCommand {
    }

    private record CandleRow(
            String instrumentUid,
            String intervalCode,
            Instant receivedAt,
            MarketView.CandlePoint candle
    ) {
    }

    private record StoredMetrics(
            BigDecimal lastPrice,
            long buyVolumeLots,
            long sellVolumeLots,
            Instant measuredAt
    ) {
    }

    private record StoredBook(
            Instant receivedAt,
            boolean consistent,
            List<MarketView.OrderLevel> bids,
            List<MarketView.OrderLevel> asks
    ) {
    }
}
