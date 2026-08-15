package ru.finmarket.analytics.web;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.finmarket.analytics.domain.MarketView;
import ru.finmarket.analytics.domain.StockInfo;
import ru.finmarket.analytics.service.MarketService;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api")
public class MarketController {

    private final MarketService marketService;

    public MarketController(MarketService marketService) {
        this.marketService = marketService;
    }

    @GetMapping("/status")
    public MarketService.Status status() {
        return marketService.status();
    }

    @GetMapping("/stocks")
    public List<StockInfo> stocks(@RequestParam(defaultValue = "") String query) {
        return marketService.findStocks(query);
    }

    @GetMapping("/market/{ticker}")
    public MarketView snapshot(@PathVariable String ticker) {
        return marketService.snapshot(ticker);
    }

    @PostMapping("/market/{ticker}/subscribe")
    public MarketView subscribe(@PathVariable String ticker) {
        return marketService.subscribe(ticker);
    }

    @ExceptionHandler(MarketService.StockNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiError notFound(MarketService.StockNotFoundException exception) {
        return new ApiError(exception.getMessage(), Instant.now());
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiError conflict(IllegalStateException exception) {
        return new ApiError(exception.getMessage(), Instant.now());
    }

    public record ApiError(String message, Instant time) {
    }
}
