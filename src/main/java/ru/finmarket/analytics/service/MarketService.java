package ru.finmarket.analytics.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.finmarket.analytics.config.TInvestProperties;
import ru.finmarket.analytics.domain.MarketEvent;
import ru.finmarket.analytics.domain.MarketView;
import ru.finmarket.analytics.domain.StoredMarketState;
import ru.finmarket.analytics.domain.StockInfo;
import ru.finmarket.analytics.gateway.MarketFeedGateway;
import ru.finmarket.analytics.persistence.MarketPersistence;
import ru.finmarket.analytics.web.MarketWebSocketHandler;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class MarketService {

    private static final Logger log = LoggerFactory.getLogger(MarketService.class);

    private final MarketFeedGateway gateway;
    private final MarketStore store;
    private final MarketWebSocketHandler webSocket;
    private final TInvestProperties properties;
    private final MarketPersistence persistence;
    private final Set<String> subscriptions = ConcurrentHashMap.newKeySet();
    private final Set<String> restoredFromStorage = ConcurrentHashMap.newKeySet();
    private volatile List<StockInfo> stocks = List.of();

    public MarketService(
            MarketFeedGateway gateway,
            MarketStore store,
            MarketWebSocketHandler webSocket,
            TInvestProperties properties,
            MarketPersistence persistence
    ) {
        this.gateway = gateway;
        this.store = store;
        this.webSocket = webSocket;
        this.properties = properties;
        this.persistence = persistence;
    }

    @PostConstruct
    void start() {
        gateway.start(this::onEvent);
        stocks = gateway.stocks();
        store.register(stocks);
        persistence.registerInstruments(stocks);
        properties.watchlist().stream()
                .filter(ticker -> stocks.stream().anyMatch(stock -> stock.ticker().equals(ticker)))
                .forEach(this::subscribeOnStartup);
    }

    public List<StockInfo> findStocks(String query) {
        String needle = query == null ? "" : query.trim().toUpperCase(Locale.ROOT);
        return stocks.stream()
                .filter(stock -> needle.isBlank()
                        || stock.ticker().contains(needle)
                        || stock.name().toUpperCase(Locale.ROOT).contains(needle))
                .toList();
    }

    public MarketView subscribe(String ticker) {
        StockInfo stock = requireStock(ticker);
        restoreFromStorage(stock);
        if (subscriptions.add(stock.ticker())) {
            try {
                gateway.subscribe(stock);
            } catch (RuntimeException exception) {
                subscriptions.remove(stock.ticker());
                throw exception;
            }
        }
        return snapshot(stock.ticker());
    }

    public MarketView snapshot(String ticker) {
        StockInfo stock = requireStock(ticker);
        return store.get(stock.ticker(), gateway.mode())
                .orElseThrow(() -> new IllegalStateException("Состояние инструмента ещё не инициализировано"));
    }

    public Status status() {
        return new Status(
                gateway.mode(), stocks.size(), subscriptions.size(), properties.orderBookDepth(), persistence.status()
        );
    }

    private void subscribeOnStartup(String ticker) {
        try {
            subscribe(ticker);
        } catch (RuntimeException exception) {
            log.warn("Не удалось автоматически подписаться на {}. Приложение продолжит работу", ticker, exception);
        }
    }

    private void restoreFromStorage(StockInfo stock) {
        if (!restoredFromStorage.add(stock.ticker())) {
            return;
        }
        try {
            persistence.loadState(stock.uid())
                    .ifPresent(state -> restore(stock, state));
        } catch (RuntimeException exception) {
            restoredFromStorage.remove(stock.ticker());
            log.warn("Не удалось восстановить {} из PostgreSQL. Продолжаем с T-Invest", stock.ticker(), exception);
        }
    }

    private void restore(StockInfo stock, StoredMarketState state) {
        store.restore(stock.ticker(), state);
        log.info(
                "{} восстановлен из PostgreSQL: {} свечей, {} сделок",
                stock.ticker(), state.candles().size(), state.trades().size()
        );
    }

    private StockInfo requireStock(String ticker) {
        String normalized = ticker == null ? "" : ticker.trim().toUpperCase(Locale.ROOT);
        return stocks.stream()
                .filter(stock -> stock.ticker().equals(normalized))
                .findFirst()
                .orElseThrow(() -> new StockNotFoundException(normalized));
    }

    private void onEvent(MarketEvent event) {
        store.accept(event);
        store.get(event.ticker(), gateway.mode()).ifPresent(view -> {
            persistence.accept(event, view);
            webSocket.publish(view);
        });
    }

    public record Status(
            String mode,
            int availableStocks,
            int activeSubscriptions,
            int orderBookDepth,
            MarketPersistence.Status storage
    ) {
    }

    public static final class StockNotFoundException extends RuntimeException {
        public StockNotFoundException(String ticker) {
            super("Акция с тикером '" + ticker + "' не найдена");
        }
    }
}
