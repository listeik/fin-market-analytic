package ru.finmarket.analytics.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record StoredMarketState(
        BigDecimal lastPrice,
        List<MarketView.CandlePoint> candles,
        MarketView.OrderBookView orderBook,
        List<MarketView.TradeTick> trades,
        long buyVolumeLots,
        long sellVolumeLots,
        Instant updatedAt
) {
    public StoredMarketState {
        candles = candles == null ? List.of() : List.copyOf(candles);
        orderBook = orderBook == null ? new MarketView.OrderBookView(List.of(), List.of(), false) : orderBook;
        trades = trades == null ? List.of() : List.copyOf(trades);
    }
}
