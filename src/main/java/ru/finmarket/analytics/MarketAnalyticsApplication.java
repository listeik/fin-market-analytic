package ru.finmarket.analytics;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import ru.finmarket.analytics.config.StorageProperties;
import ru.finmarket.analytics.config.TInvestProperties;

@SpringBootApplication
@EnableConfigurationProperties({TInvestProperties.class, StorageProperties.class})
public class MarketAnalyticsApplication {

    public static void main(String[] args) {
        SpringApplication.run(MarketAnalyticsApplication.class, args);
    }
}
