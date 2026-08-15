package ru.finmarket.analytics.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "storage")
public record StorageProperties(
        int queueCapacity,
        int batchSize,
        Duration flushInterval,
        Duration metricsSampleInterval,
        Duration orderBookSampleInterval
) {
    public StorageProperties {
        queueCapacity = queueCapacity <= 0 ? 20_000 : queueCapacity;
        batchSize = batchSize <= 0 ? 250 : batchSize;
        flushInterval = positiveOrDefault(flushInterval, Duration.ofMillis(500));
        metricsSampleInterval = positiveOrDefault(metricsSampleInterval, Duration.ofSeconds(5));
        orderBookSampleInterval = positiveOrDefault(orderBookSampleInterval, Duration.ofSeconds(30));
    }

    private static Duration positiveOrDefault(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }
}
