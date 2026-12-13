package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class ResearchDataControllerTest {
    @Test
    void appliesHistoricalCutoffToPriceQueries() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        ResearchDataController controller = new ResearchDataController(jdbc);
        LocalDate asOfDate = LocalDate.of(2026, 12, 4);

        controller.data("prices", "AAPL", 42L, 100, "quarterly", asOfDate);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> parameters = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForList(sql.capture(), parameters.capture());
        assertThat(sql.getValue()).contains("p.observation_date <= ?");
        assertThat(parameters.getValue()).containsExactly("AAPL", "AAPL", 42L, 42L, asOfDate, asOfDate, 100);
    }

    @Test
    void listsOnlyDatesWithCollectedCompanyHistory() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        ResearchDataController controller = new ResearchDataController(jdbc);

        controller.data("history-dates", null, 42L, 5000, "quarterly", null);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> parameters = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForList(sql.capture(), parameters.capture());
        assertThat(sql.getValue()).contains("daily_prices", "option_daily_observations",
                "option_open_interest_observations", "normalized_financial_metrics",
                "p.observation_date::date", "o.observation_date::date", "oi.observation_date::date",
                "f.filed_at::date", "f.publication_date::date", "m.filing_date::date");
        assertThat(parameters.getValue()).containsExactly(null, null, 42L, 42L, 5000);
    }
}