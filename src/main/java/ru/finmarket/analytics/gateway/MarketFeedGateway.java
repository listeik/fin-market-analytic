package ru.finmarket.analytics.gateway;

import ru.finmarket.analytics.domain.MarketEvent;
import ru.finmarket.analytics.domain.StockInfo;

import java.util.List;
import java.util.function.Consumer;

public interface MarketFeedGateway extends AutoCloseable {

    String mode();

    void start(Consumer<MarketEvent> listener);

    List<StockInfo> stocks();

    void subscribe(StockInfo stock);

    @Override
    void close();
}
