package ru.finmarket.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import ru.finmarket.analytics.persistence.MarketPersistence;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "t-invest.token=",
        "t-invest.watchlist=SBER",
        "t-invest.order-book-depth=5",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration"
})
@AutoConfigureMockMvc
class MarketAnalyticsApplicationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private MarketPersistence persistence;

    @Test
    void startsInDemoModeWithoutToken() throws Exception {
        mockMvc.perform(get("/api/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("DEMO"))
                .andExpect(jsonPath("$.availableStocks").value(8));
    }

    @Test
    void exposesStocksAndMarketSnapshot() throws Exception {
        mockMvc.perform(get("/api/stocks").param("query", "Сбер"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].ticker").value("SBER"));

        mockMvc.perform(post("/api/market/SBER/subscribe"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.instrument.ticker").value("SBER"))
                .andExpect(jsonPath("$.mode").value("DEMO"))
                .andExpect(jsonPath("$.candles").isArray());
    }
}
