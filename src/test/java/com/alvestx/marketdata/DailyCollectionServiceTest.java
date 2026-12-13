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

        assertThat(DailyCollectionService.containsObservationDate(List.of(priorBar), requestedSession)).isFalse();
        assertThat(DailyCollectionService.containsObservationDate(List.of(priorBar, bar(requestedSession)), requestedSession)).isTrue();
    }

    private static DailyBar bar(LocalDate date) {
        return new DailyBar(date, null, null, null, null, null, null, null, null, null, null, null, null,
                new ObjectMapper().createObjectNode());
    }
}