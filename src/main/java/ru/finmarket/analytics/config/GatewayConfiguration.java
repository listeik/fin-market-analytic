package ru.finmarket.analytics.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.finmarket.analytics.gateway.DemoMarketFeedGateway;
import ru.finmarket.analytics.gateway.LiveTInvestGateway;
import ru.finmarket.analytics.gateway.MarketFeedGateway;

@Configuration
public class GatewayConfiguration {

    private static final Logger log = LoggerFactory.getLogger(GatewayConfiguration.class);

    @Bean
    MarketFeedGateway marketFeedGateway(TInvestProperties properties) {
        if (properties.liveMode()) {
            log.info("INVEST_TOKEN найден: включаем read-only поток T-Invest API");
            return new LiveTInvestGateway(properties);
        }
        log.warn("INVEST_TOKEN не задан: приложение запущено с синтетическими демо-данными");
        return new DemoMarketFeedGateway(properties.watchlist(), properties.orderBookDepth());
    }
}
