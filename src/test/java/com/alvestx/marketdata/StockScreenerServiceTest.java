package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alvestx.marketdata.StockScreenerRequest.FilterNode;
import com.alvestx.marketdata.StockScreenerRequest.Sort;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class StockScreenerServiceTest {
    @Test
    void bindsSortAndFiltersAndReturnsPagedResults() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(Map.of("ticker", "AAPL")));
        ScreenerMetricRegistry registry = new ScreenerMetricRegistry();
        StockScreenerService service = new StockScreenerService(jdbc, registry,
                new ScreenerFilterCompiler(registry));
        FilterNode filters = new FilterNode("AND", List.of(new FilterNode("GT", null,
                "ratios.revenue_yoy_growth", new BigDecimal("20"), null, null, null, null)), null, null, null, null, null, null);
        StockScreenerRequest request = new StockScreenerRequest("AAPL", null, filters,
                new Sort("income.revenue", "DESC"), 2, 25, true, null);

        StockScreenerService.ScreenerResult result = service.query(request);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.results()).hasSize(1);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Object[]> parameters = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForList(sql.capture(), parameters.capture());
        verify(jdbc).queryForObject(countSql.capture(), eq(Long.class), any(Object[].class));
        assertThat(sql.getValue()).contains("sort_metric.canonical_metric = ?", "ILIKE ?", "cm.value * 100 > ?", "LIMIT ? OFFSET ?");
        assertThat(countSql.getValue()).contains("WHERE c.universe_source = 'SEC_EDGAR'");
        assertThat(parameters.getValue()).containsExactly("income.revenue", "%AAPL%", "%AAPL%",
                "ratios.revenue_yoy_growth", new BigDecimal("20"), 25, 50L);
    }
}