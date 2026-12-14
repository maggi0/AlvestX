package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.alvestx.marketdata.provider.TiingoAdapter.DailyBar;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class DailyCollectionServiceTest {
    @Test
    void onlyTreatsTheRequestedTradingDateAsAvailable() {
        LocalDate priorSession = LocalDate.of(2026, 12, 4);
        LocalDate requestedSession = LocalDate.of(2026, 12, 7);
        DailyBar priorBar = bar(priorSession);

        assertThat(DailyCollectionService.containsUsableObservationDate(List.of(priorBar), requestedSession)).isFalse();
        assertThat(DailyCollectionService.containsUsableObservationDate(List.of(priorBar, bar(requestedSession)), requestedSession)).isTrue();
    }

    @Test
    void doesNotTreatADailyBarWithoutCloseOrVolumeAsCollected() {
        LocalDate requestedSession = LocalDate.of(2026, 12, 7);

        assertThat(DailyCollectionService.containsUsableObservationDate(List.of(barWithoutVolume(requestedSession)), requestedSession)).isFalse();
        assertThat(DailyCollectionService.containsUsableObservationDate(List.of(barWithoutClose(requestedSession)), requestedSession)).isFalse();
    }

    private static DailyBar bar(LocalDate date) {
        return new DailyBar(date, new java.math.BigDecimal("1"), new java.math.BigDecimal("2"), new java.math.BigDecimal("0.5"),
                new java.math.BigDecimal("1.5"), new java.math.BigDecimal("10001"), null, null, null, null, null, null, null,
                new ObjectMapper().createObjectNode());
    }

    private static DailyBar barWithoutVolume(LocalDate date) {
        return new DailyBar(date, new java.math.BigDecimal("1"), new java.math.BigDecimal("2"), new java.math.BigDecimal("0.5"),
                new java.math.BigDecimal("1.5"), null, null, null, null, null, null, null, null,
                new ObjectMapper().createObjectNode());
    }

    private static DailyBar barWithoutClose(LocalDate date) {
        return new DailyBar(date, new java.math.BigDecimal("1"), new java.math.BigDecimal("2"), new java.math.BigDecimal("0.5"),
                null, new java.math.BigDecimal("10001"), null, null, null, null, null, null, null,
                new ObjectMapper().createObjectNode());
    }
}