package com.alvestx.marketdata;

import com.alvestx.fundamentals.FmpCollectionService;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;

@Component
public class IngestionScheduler {
    private static final Logger log = LoggerFactory.getLogger(IngestionScheduler.class);
    private final SecIngestionService sec;
    private final DailyCollectionService prices;
    private final FmpCollectionService fmp;
    private final AlpacaOptionsCollectionService options;
    private final AlpacaMarketWidePriceCollectionService alpacaPrices;
    private final TaskScheduler taskScheduler;
    private final boolean collectOnClosedDays;
    private final AtomicBoolean secRunning = new AtomicBoolean();
    private final AtomicBoolean pricesRunning = new AtomicBoolean();
    private final AtomicBoolean fmpRunning = new AtomicBoolean();
    private final AtomicBoolean eodRunning = new AtomicBoolean();
    private final AtomicBoolean alpacaPriceRunning = new AtomicBoolean();
    private final AtomicBoolean alpacaOptionsRunning = new AtomicBoolean();
    private final AtomicBoolean alpacaBackfillRunning = new AtomicBoolean();
    private final AtomicBoolean manualRequestPending = new AtomicBoolean();

    public IngestionScheduler(SecIngestionService sec, DailyCollectionService prices, FmpCollectionService fmp,
            AlpacaOptionsCollectionService options, AlpacaMarketWidePriceCollectionService alpacaPrices,
            TaskScheduler taskScheduler,
            @Value("${ingestion.schedule.collect-on-closed-days:${TIINGO_COLLECT_ON_CLOSED_DAYS:false}}") boolean collectOnClosedDays) {
        this.sec = sec; this.prices = prices; this.fmp = fmp; this.options=options; this.alpacaPrices=alpacaPrices;
        this.taskScheduler = taskScheduler;
        this.collectOnClosedDays = collectOnClosedDays;
    }

    @Scheduled(fixedDelayString = "${ingestion.schedule.sec-poll-interval:PT6H}",
            initialDelayString = "${ingestion.schedule.sec-initial-delay:PT6H}")
    public void pollSec() { runOnce("SEC", secRunning, sec::pollWatchlist); }

    @Scheduled(fixedDelayString = "${ingestion.schedule.prices-poll-interval:PT15M}",
            initialDelayString = "${ingestion.schedule.prices-initial-delay:PT15M}")
    public void collectPrices() { runOnce("Tiingo", pricesRunning, prices::collectPrices); }

    @Scheduled(cron = "${ingestion.schedule.fmp-cron:0 0 8 * * MON-FRI}", zone = "America/New_York")
    public void collectFmp() { runOnce("FMP", fmpRunning, fmp::collectSupplementaryFundamentals); }

    @Scheduled(cron = "${ingestion.schedule.fmp-closed-day-cron:0 0 8 * * SAT,SUN}", zone = "America/New_York")
    public void collectFmpOnWeekend() {
        if (collectOnClosedDays) runOnce("FMP", fmpRunning, fmp::collectSupplementaryFundamentals);
    }

    /** Polls only after the NYSE close plus the configured availability buffer; weekend polls retry pending dates. */
    @Scheduled(fixedDelayString = "${ingestion.schedule.eod-poll-interval:PT1H}",
            initialDelayString = "${ingestion.schedule.eod-initial-delay:PT10M}")
    public void collectEndOfDayData() {
        log.info("EOD provider poll triggered (market-close gate and availability buffer are evaluated by each collection service)");
        runOnce("EOD Alpaca", eodRunning, this::collectAlpacaEod);
    }

    @Scheduled(fixedDelayString = "${providers.alpaca.prices.backfill-poll-interval:PT5M}")
    public void processAlpacaPriceBackfill() {
        runOnce("Alpaca IEX price backfill", alpacaBackfillRunning, alpacaPrices::processBackfillSlice);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void collectOnStartup() {
        log.info("Running initial ingestion for SEC, Tiingo, and FMP after application startup");
        collectAll(true);
    }

    public boolean requestImmediateCollection() {
        if (secRunning.get() || pricesRunning.get() || fmpRunning.get() || eodRunning.get() ||
                !manualRequestPending.compareAndSet(false, true)) {
            log.info("Rejecting manual collection request: another collection is queued or running");
            return false;
        }
        try {
            taskScheduler.schedule(() -> {
                try {
                    log.info("Running manually requested ingestion; forcing Tiingo price collection for the latest trading date");
                    collectAll(true);
                    runOnce("EOD Alpaca", eodRunning, this::collectAlpacaEod);
                } finally {
                    manualRequestPending.set(false);
                }
            }, Instant.now());
            log.info("Queued manual collection for SEC, Tiingo, FMP, and Alpaca");
            return true;
        } catch (RuntimeException e) {
            manualRequestPending.set(false);
            throw e;
        }
    }

    public boolean requestProviderCollection(String provider) {
        AtomicBoolean running=switch(provider.toUpperCase(java.util.Locale.ROOT)) {
            case "FMP" -> fmpRunning;
            case "ALPACA" -> eodRunning;
            default -> throw new IllegalArgumentException("Unsupported provider: "+provider);
        };
        if(!running.compareAndSet(false,true))return false;
        try {
            taskScheduler.schedule(()->{
                try {
                    switch(provider.toUpperCase(java.util.Locale.ROOT)) {
                        case "FMP" -> fmp.collectSupplementaryFundamentals();
                        case "ALPACA" -> collectAlpacaEod();
                    }
                } catch(Exception e) { log.error("Manual {} ingestion failed",provider,e); }
                finally { running.set(false); }
            },Instant.now());
            return true;
        } catch(RuntimeException e) { running.set(false);throw e; }
    }

    private void collectAll(boolean forcePrices) {
        pollSec();
        if (forcePrices) runOnce("Tiingo", pricesRunning, () -> prices.collectPrices(true));
        else collectPrices();
        collectFmp();
    }

    private void collectAlpacaEod() {
        runOnce("Alpaca market-wide IEX prices", alpacaPriceRunning, alpacaPrices::collectLatest);
        runOnce("Alpaca EOD options", alpacaOptionsRunning, options::collect);
    }

    private void runOnce(String provider, AtomicBoolean running, Runnable collection) {
        if (!running.compareAndSet(false, true)) {
            log.info("Skipping overlapping {} ingestion run", provider);
            return;
        }
        try {
            collection.run();
        } catch (Exception e) {
            log.error("{} ingestion run failed", provider, e);
        } finally {
            running.set(false);
        }
    }
}
