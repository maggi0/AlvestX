package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alvestx.fundamentals.FmpCollectionService;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.TaskScheduler;

class IngestionSchedulerTest {
    @Test
    void startupCollectionForcesPricesForTheLatestEligibleSession() {
        SecIngestionService sec = mock(SecIngestionService.class);
        DailyCollectionService prices = mock(DailyCollectionService.class);
        FmpCollectionService fmp = mock(FmpCollectionService.class);
        AlpacaOptionsCollectionService options = mock(AlpacaOptionsCollectionService.class);
        AlpacaMarketWidePriceCollectionService alpacaPrices = mock(AlpacaMarketWidePriceCollectionService.class);
        IngestionScheduler scheduler = new IngestionScheduler(sec, prices, fmp, options, alpacaPrices,
                mock(TaskScheduler.class), false);

        scheduler.collectOnStartup();

        verify(prices).collectPrices(true);
    }
    @Test
    void manualCollectionIncludesAlpaca() {
        SecIngestionService sec = mock(SecIngestionService.class);
        DailyCollectionService prices = mock(DailyCollectionService.class);
        FmpCollectionService fmp = mock(FmpCollectionService.class);
        AlpacaOptionsCollectionService options = mock(AlpacaOptionsCollectionService.class);
        AlpacaMarketWidePriceCollectionService alpacaPrices = mock(AlpacaMarketWidePriceCollectionService.class);
        TaskScheduler taskScheduler = mock(TaskScheduler.class);
        AtomicReference<Runnable> queued = new AtomicReference<>();
        when(taskScheduler.schedule(any(Runnable.class), any(Instant.class))).thenAnswer(invocation -> {
            queued.set(invocation.getArgument(0));
            return null;
        });
        IngestionScheduler scheduler = new IngestionScheduler(sec, prices, fmp, options, alpacaPrices, taskScheduler, false);

        assertThat(scheduler.requestImmediateCollection()).isTrue();
        queued.get().run();

        verify(sec).pollWatchlist();
        verify(prices).collectPrices(true);
        verify(fmp).collectSupplementaryFundamentals();
        verify(alpacaPrices).collectLatest();
        verify(options).collect();
    }
}