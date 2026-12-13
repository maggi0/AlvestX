package com.alvestx.marketdata;

import com.alvestx.marketdata.StrategyComparisonService.Comparison;
import com.alvestx.marketdata.StrategyComparisonService.StrategyComparisonRequest;
import com.alvestx.marketdata.StrategyComparisonService.StrategyCoverage;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/strategies")
public class StrategyComparisonController {
    private final StrategyComparisonService strategies;

    public StrategyComparisonController(StrategyComparisonService strategies) { this.strategies = strategies; }

    @GetMapping("/coverage")
    public StrategyCoverage coverage() { return strategies.coverage(); }

    @GetMapping("/metrics")
    public List<StrategyComparisonService.SignalMetric> metrics() { return strategies.metrics(); }

    @PostMapping("/compare")
    public Comparison compare(@RequestBody(required = false) StrategyComparisonRequest request) {
        return strategies.compare(request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalidRequest(IllegalArgumentException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message",
                exception.getMessage() == null ? "Invalid strategy comparison" : exception.getMessage()));
    }
}