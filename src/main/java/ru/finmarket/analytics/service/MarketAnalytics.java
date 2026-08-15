package ru.finmarket.analytics.service;

import ru.finmarket.analytics.domain.MarketView;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

public final class MarketAnalytics {

    private static final BigDecimal TWO = BigDecimal.valueOf(2);

    private MarketAnalytics() {
    }

    public static MarketView.Metrics calculate(
            List<MarketView.OrderLevel> bids,
            List<MarketView.OrderLevel> asks,
            long buyVolume,
            long sellVolume
    ) {
        long bidVolume = bids.stream().mapToLong(MarketView.OrderLevel::quantityLots).sum();
        long askVolume = asks.stream().mapToLong(MarketView.OrderLevel::quantityLots).sum();
        BigDecimal bestBid = bids.isEmpty() ? null : bids.getFirst().price();
        BigDecimal bestAsk = asks.isEmpty() ? null : asks.getFirst().price();
        BigDecimal spread = bestBid == null || bestAsk == null ? null : bestAsk.subtract(bestBid);

        long total = bidVolume + askVolume;
        double imbalance = total == 0 ? 0 : (double) (bidVolume - askVolume) / total;
        BigDecimal microprice = null;
        if (bestBid != null && bestAsk != null && !bids.isEmpty() && !asks.isEmpty()) {
            long topBid = bids.getFirst().quantityLots();
            long topAsk = asks.getFirst().quantityLots();
            long topTotal = topBid + topAsk;
            microprice = topTotal == 0
                    ? bestBid.add(bestAsk).divide(TWO, 9, RoundingMode.HALF_UP)
                    : bestAsk.multiply(BigDecimal.valueOf(topBid))
                    .add(bestBid.multiply(BigDecimal.valueOf(topAsk)))
                    .divide(BigDecimal.valueOf(topTotal), 9, RoundingMode.HALF_UP)
                    .stripTrailingZeros();
        }
        return new MarketView.Metrics(
                bestBid, bestAsk, spread, microprice, imbalance,
                bidVolume, askVolume, buyVolume, sellVolume, buyVolume - sellVolume
        );
    }
}
