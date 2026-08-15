package ru.finmarket.analytics.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record MarketView(
        StockInfo instrument,
        String mode,
        boolean connected,
        BigDecimal lastPrice,
        Metrics metrics,
        List<CandlePoint> candles,
        OrderBookView orderBook,
        List<TradeTick> trades,
        Instant updatedAt
) {
    public record Metrics(
            BigDecimal bestBid,
            BigDecimal bestAsk,
            BigDecimal spread,
            BigDecimal microprice,
            double imbalance,
            long bidVolumeLots,
            long askVolumeLots,
            long buyVolumeLots,
            long sellVolumeLots,
            long cvdLots
    ) {
    }

    public record CandlePoint(
            Instant time,
            BigDecimal open,
            BigDecimal high,
            BigDecimal low,
            BigDecimal close,
            long volumeLots,
            long buyVolumeLots,
            long sellVolumeLots
    ) {
    }

    public record OrderLevel(BigDecimal price, long quantityLots, long quantityShares) {
    }

    public record OrderBookView(List<OrderLevel> bids, List<OrderLevel> asks, boolean consistent) {
    }

    public record TradeTick(
            Instant time,
            BigDecimal price,
            long quantityLots,
            long quantityShares,
            Side side
    ) {
        public enum Side { BUY, SELL }
    }
}
