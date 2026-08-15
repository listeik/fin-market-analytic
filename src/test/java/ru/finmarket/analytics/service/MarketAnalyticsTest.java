package ru.finmarket.analytics.service;

import org.junit.jupiter.api.Test;
import ru.finmarket.analytics.domain.MarketView;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class MarketAnalyticsTest {

    @Test
    void calculatesOrderBookMetricsAndCvd() {
        var bids = List.of(level("100", 60), level("99", 40));
        var asks = List.of(level("101", 30), level("102", 20));

        MarketView.Metrics metrics = MarketAnalytics.calculate(bids, asks, 240, 190);

        assertThat(metrics.bestBid()).isEqualByComparingTo("100");
        assertThat(metrics.bestAsk()).isEqualByComparingTo("101");
        assertThat(metrics.spread()).isEqualByComparingTo("1");
        assertThat(metrics.bidVolumeLots()).isEqualTo(100);
        assertThat(metrics.askVolumeLots()).isEqualTo(50);
        assertThat(metrics.imbalance()).isCloseTo(1.0 / 3.0, within(0.000_001));
        assertThat(metrics.microprice()).isEqualByComparingTo("100.666666667");
        assertThat(metrics.cvdLots()).isEqualTo(50);
    }

    @Test
    void returnsNeutralMetricsForAnEmptyBook() {
        MarketView.Metrics metrics = MarketAnalytics.calculate(List.of(), List.of(), 0, 0);

        assertThat(metrics.bestBid()).isNull();
        assertThat(metrics.bestAsk()).isNull();
        assertThat(metrics.spread()).isNull();
        assertThat(metrics.microprice()).isNull();
        assertThat(metrics.imbalance()).isZero();
    }

    private static MarketView.OrderLevel level(String price, long lots) {
        return new MarketView.OrderLevel(new BigDecimal(price), lots, lots * 10);
    }
}
