package ru.finmarket.analytics.domain;

public record StockInfo(
        String ticker,
        String name,
        String uid,
        String figi,
        int lot,
        String currency,
        String classCode
) {
}
