package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class ScreenerComparisonServiceTest {
    @Test
    void bindsSelectedSecurityIdsAndReturnsSourceMetrics() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                Map.of("companyId", 1L, "cik", "0000000001", "companyName", "Alpha Inc", "securityId", 11L,
                        "ticker", "ALPH", "exchange", "NASDAQ", "metricsUpdatedAt", Instant.parse("2026-12-10T00:00:00Z"), "metrics", "{}"),
                Map.of("companyId", 2L, "cik", "0000000002", "companyName", "Beta Inc", "securityId", 12L,
                        "ticker", "BETA", "exchange", "NYSE", "metricsUpdatedAt", Instant.parse("2026-12-11T00:00:00Z"), "metrics", "{}")));
        ScreenerComparisonService service = new ScreenerComparisonService(jdbc);

        ScreenerComparisonService.ComparisonResponse response = service.compare(
                new ScreenerComparisonService.ComparisonRequest(List.of(11L, 12L)));

        assertThat(response.companies()).extracting(ScreenerComparisonService.ComparisonCompany::ticker)
                .containsExactly("ALPH", "BETA");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> parameters = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForList(sql.capture(), parameters.capture());
        assertThat(sql.getValue()).contains("s.id IN (?,?)", "CONFLICTING_MAPPING", "options.call_open_interest");
        assertThat(parameters.getValue()).containsExactly(11L, 12L);
    }

    @Test
    void rejectsInvalidSelectionsBeforeQuerying() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ScreenerComparisonService service = new ScreenerComparisonService(jdbc);

        assertThatThrownBy(() -> service.compare(new ScreenerComparisonService.ComparisonRequest(List.of(11L))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("between 2 and 5");
        assertThatThrownBy(() -> service.compare(new ScreenerComparisonService.ComparisonRequest(List.of(11L, 11L))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("positive and unique");
        assertThatThrownBy(() -> service.compare(new ScreenerComparisonService.ComparisonRequest(List.of(11L, 12L, 13L, 14L, 15L, 16L))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("between 2 and 5");
        verifyNoInteractions(jdbc);
    }
}