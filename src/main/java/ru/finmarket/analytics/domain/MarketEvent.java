package ru.finmarket.analytics.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public sealed interface MarketEvent {
    String ticker();

    Instant time();

    record Price(String ticker, Instant time, BigDecimal value) implements MarketEvent {
    }

    record Book(
            String ticker,
            Instant time,
            List<MarketView.OrderLevel> bids,
            List<MarketView.OrderLevel> asks,
            boolean consistent
    ) implements MarketEvent {
    }

    record Trade(String ticker, Instant time, MarketView.TradeTick tick) implements MarketEvent {
    }

    record Candle(
            String ticker,
            Instant time,
            String intervalCode,
            MarketView.CandlePoint candle
    ) implements MarketEvent {
    }

    record History(
            String ticker,
            Instant time,
            String intervalCode,
            List<MarketView.CandlePoint> candles
    ) implements MarketEvent {
    }
}
