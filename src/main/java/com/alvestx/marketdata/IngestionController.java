package com.alvestx.marketdata;

import com.alvestx.fundamentals.ProviderConflictService;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class IngestionController {
    private final IngestionAuditService audit;
    private final ProviderConflictService conflicts;
    private final IngestionScheduler scheduler;
    private final AlpacaMarketWidePriceCollectionService alpacaPrices;
    public IngestionController(IngestionAuditService audit, ProviderConflictService conflicts, IngestionScheduler scheduler,
            AlpacaMarketWidePriceCollectionService alpacaPrices) {
        this.audit = audit; this.conflicts = conflicts; this.scheduler = scheduler; this.alpacaPrices = alpacaPrices;
    }

    @PostMapping("/api/ingestion/run")
    public ResponseEntity<Map<String, String>> runNow() {
        if (!scheduler.requestImmediateCollection()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "A collection run is already queued or running"));
        }
        return ResponseEntity.accepted().body(Map.of("message", "Collection run queued for SEC, Tiingo, FMP, and Alpaca; Tiingo checks the latest trading date, Alpaca waits for its EOD availability buffer, and FMP uses the closed-day setting when configured"));
    }

    @GetMapping({"/api/ingestion/runs","/api/admin/data-ingestion/jobs"})
    public List<IngestionAuditService.RunSummary> runs(@RequestParam(defaultValue = "50") int limit) {
        return audit.recentRuns(limit);
    }

    @GetMapping("/api/admin/data-ingestion/jobs/{id}")
    public ResponseEntity<IngestionAuditService.RunSummary> run(@PathVariable long id) {
        var result=audit.run(id);return result==null?ResponseEntity.notFound().build():ResponseEntity.ok(result);
    }

    @PostMapping("/api/admin/data-ingestion/{provider}/run")
    public ResponseEntity<Map<String,String>> runProvider(@PathVariable String provider) {
        try { return scheduler.requestProviderCollection(provider)
                ?ResponseEntity.accepted().body(Map.of("message",provider+" ingestion queued"))
                :ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message",provider+" ingestion is already running")); }
        catch(IllegalArgumentException e){return ResponseEntity.badRequest().body(Map.of("message",e.getMessage()));}
    }

    @GetMapping("/api/admin/data-ingestion/alpaca/prices/backfill")
    public List<AlpacaMarketWidePriceCollectionService.BackfillJob> alpacaPriceBackfills(
            @RequestParam(defaultValue = "20") int limit) {
        return alpacaPrices.backfillJobs(limit);
    }

    @PostMapping("/api/admin/data-ingestion/alpaca/prices/backfill")
    public ResponseEntity<?> queueAlpacaPriceBackfill(
            @RequestBody AlpacaMarketWidePriceCollectionService.BackfillRequest request) {
        try { return ResponseEntity.accepted().body(alpacaPrices.enqueueBackfill(request)); }
        catch (IllegalArgumentException invalid) { return ResponseEntity.badRequest().body(Map.of("message", invalid.getMessage())); }
    }

    @GetMapping("/api/ingestion/usage")
    public List<IngestionAuditService.ProviderUsage> usage(@RequestParam(defaultValue = "30") int days) {
        return audit.usage(days);
    }

    @GetMapping("/api/ingestion/conflicts")
    public List<ProviderConflictService.Conflict> conflicts(@RequestParam(defaultValue = "50") int limit) {
        return conflicts.recent(limit);
    }
}
