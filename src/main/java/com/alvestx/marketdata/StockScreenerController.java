package com.alvestx.marketdata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/screener")
public class StockScreenerController {
    private final StockScreenerService screener;
    private final ScreenerSavedScreenService savedScreens;
    private final ScreenerComparisonService comparison;
    private final ScreenerPresetRegistry presets;
    private final ObjectMapper objectMapper;

    public StockScreenerController(StockScreenerService screener, ScreenerSavedScreenService savedScreens,
            ScreenerComparisonService comparison, ScreenerPresetRegistry presets, ObjectMapper objectMapper) {
        this.screener = screener;
        this.savedScreens = savedScreens;
        this.comparison = comparison;
        this.presets = presets;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/metrics")
    public List<StockScreenerService.MetricCoverage> metrics() { return screener.metricCoverage(); }

    @GetMapping("/summary")
    public StockScreenerService.ScreenerSummary summary() { return screener.summary(); }

    @GetMapping("/presets")
    public List<ScreenerPresetRegistry.Preset> presets() { return presets.all(); }

    @PostMapping("/query")
    public StockScreenerService.ScreenerResult query(@RequestBody(required = false) StockScreenerRequest request) {
        return screener.query(request);
    }

    @PostMapping("/compare")
    public ScreenerComparisonService.ComparisonResponse compare(
            @RequestBody ScreenerComparisonService.ComparisonRequest request) {
        return comparison.compare(request);
    }

    @GetMapping("/saved-screens")
    public List<ScreenerSavedScreenService.SavedScreen> savedScreens() { return savedScreens.list(); }

    @PostMapping("/saved-screens")
    public ScreenerSavedScreenService.SavedScreen saveScreen(
            @RequestBody ScreenerSavedScreenService.SaveScreenRequest request) {
        return savedScreens.save(request);
    }

    @PutMapping("/saved-screens/{id}")
    public ScreenerSavedScreenService.SavedScreen updateScreen(@PathVariable long id,
            @RequestBody ScreenerSavedScreenService.SaveScreenRequest request) {
        return savedScreens.update(id, request);
    }

    @DeleteMapping("/saved-screens/{id}")
    public ResponseEntity<Void> deleteScreen(@PathVariable long id) {
        savedScreens.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/export", produces = "text/csv")
    public ResponseEntity<byte[]> export(@RequestBody(required = false) StockScreenerRequest request) {
        StockScreenerRequest exportRequest = request == null
                ? new StockScreenerRequest(null, null, null, null, 0, 10000, false, null)
                : new StockScreenerRequest(request.search(), request.exchanges(), request.filters(), request.sort(),
                        0, 10000, request.requireFinancialData(), request.requiredMetrics());
        StockScreenerService.ScreenerResult result = screener.export(exportRequest);
        List<String> metricIds = screener.metricCoverage().stream()
                .filter(metric -> !metric.unit().equals("text"))
                .map(StockScreenerService.MetricCoverage::id).toList();
        List<String> headers = new ArrayList<>(List.of("ticker", "companyName", "exchange", "cik"));
        headers.addAll(metricIds);
        StringBuilder csv = new StringBuilder(headers.stream().map(StockScreenerController::csv).collect(java.util.stream.Collectors.joining(","))).append("\r\n");
        for (Map<String, Object> row : result.results()) {
            JsonNode metrics = parseMetrics(row.get("metrics"));
            List<String> cells = new ArrayList<>(List.of(text(row.get("ticker")), text(row.get("companyName")),
                    text(row.get("exchange")), text(row.get("cik"))));
            for (String metric : metricIds) cells.add(metrics.path(metric).path("valueExact").asText(""));
            csv.append(cells.stream().map(StockScreenerController::csv).collect(java.util.stream.Collectors.joining(","))).append("\r\n");
        }
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=alvestx-screener.csv")
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalidRequest(IllegalArgumentException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message",
                exception.getMessage() == null ? "Invalid screener request" : exception.getMessage()));
    }

    private JsonNode parseMetrics(Object metrics) {
        try { return objectMapper.readTree(metrics == null ? "{}" : metrics.toString()); }
        catch (Exception ignored) { return objectMapper.createObjectNode(); }
    }

    private static String text(Object value) { return value == null ? "" : value.toString(); }
    private static String csv(String value) { return "\"" + value.replace("\"", "\"\"") + "\""; }
}