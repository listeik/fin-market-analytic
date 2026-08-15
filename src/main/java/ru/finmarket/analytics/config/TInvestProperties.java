package ru.finmarket.analytics.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "t-invest")
public record TInvestProperties(
        String token,
        List<String> watchlist,
        int orderBookDepth,
        int maxSubscriptions
) {
    public TInvestProperties {
        token = token == null ? "" : token.trim();
        watchlist = watchlist == null || watchlist.isEmpty()
                ? List.of("SBER", "GAZP", "LKOH", "YDEX", "ROSN")
                : watchlist.stream().map(String::trim).map(String::toUpperCase).toList();
        orderBookDepth = orderBookDepth <= 0 ? 10 : orderBookDepth;
        maxSubscriptions = maxSubscriptions <= 0 ? 10 : maxSubscriptions;
    }

    public boolean liveMode() {
        return !token.isBlank();
    }
}
