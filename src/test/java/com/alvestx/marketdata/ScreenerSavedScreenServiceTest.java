package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alvestx.marketdata.ScreenerSavedScreenService.SaveScreenRequest;
import com.alvestx.marketdata.ScreenerSavedScreenService.SavedScreen;
import com.alvestx.marketdata.ScreenerSavedScreenService.ScreenDefinition;
import com.alvestx.marketdata.StockScreenerRequest.FilterNode;
import com.alvestx.marketdata.StockScreenerRequest.Sort;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ScreenerSavedScreenServiceTest {
    @Test
    void savesAndReloadsValidatedScreenDefinition() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<String> storedDefinition = new AtomicReference<>();
        doAnswer(invocation -> {
            Object[] invocationArguments = invocation.getArguments();
            Object[] arguments = invocationArguments.length == 3 && invocationArguments[2] instanceof Object[] values
                    ? values : Arrays.copyOfRange(invocationArguments, 2, invocationArguments.length);
            storedDefinition.set((String) arguments[2]);
            return 91L;
        }).when(jdbc).queryForObject(anyString(), eq(Long.class), any(Object[].class));
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<SavedScreen> rowMapper = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(91L);
            when(rs.getString("name")).thenReturn("Growth screen");
            when(rs.getString("description")).thenReturn("Growth and margins");
            when(rs.getString("definition")).thenAnswer(ignored -> storedDefinition.get());
            Timestamp timestamp = Timestamp.from(Instant.parse("2026-12-14T12:00:00Z"));
            when(rs.getTimestamp("created_at")).thenReturn(timestamp);
            when(rs.getTimestamp("updated_at")).thenReturn(timestamp);
            return List.of(rowMapper.mapRow(rs, 0));
        }).when(jdbc).query(anyString(), any(RowMapper.class), any(Object[].class));

        ScreenerSavedScreenService service = new ScreenerSavedScreenService(jdbc, mapper,
                new ScreenerMetricRegistry(), new ScreenerFilterCompiler(new ScreenerMetricRegistry()));
        FilterNode filter = new FilterNode("GT", null, "ratios.revenue_yoy_growth",
                new BigDecimal("20"), null, null, null, null);
        SaveScreenRequest request = new SaveScreenRequest("  Growth screen  ", "Growth and margins",
                new ScreenDefinition(" NVDA ", null, filter,
                        new Sort("income.revenue", "desc"), List.of("income.revenue"), false, null));

        SavedScreen saved = service.save(request);

        assertThat(saved.id()).isEqualTo(91L);
        assertThat(saved.name()).isEqualTo("Growth screen");
        assertThat(saved.definition().search()).isEqualTo("NVDA");
        assertThat(saved.definition().sort().direction()).isEqualTo("DESC");
        assertThat(mapper.readTree(storedDefinition.get()).path("filters").path("metric").asText())
                .isEqualTo("ratios.revenue_yoy_growth");
        verify(jdbc).queryForObject(anyString(), eq(Long.class), any(Object[].class));
    }

    @Test
    void rejectsUnsupportedMetricBeforeWriting() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ScreenerMetricRegistry registry = new ScreenerMetricRegistry();
        ScreenerSavedScreenService service = new ScreenerSavedScreenService(jdbc, new ObjectMapper(), registry,
                new ScreenerFilterCompiler(registry));
        FilterNode filter = new FilterNode("GT", null, "valuation.pe", BigDecimal.ONE,
                null, null, null, null);
        SaveScreenRequest request = new SaveScreenRequest("Unsupported", null,
                new ScreenDefinition(null, null, filter, null, List.of(), false, null));

        assertThatThrownBy(() -> service.save(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported screener metric");
    }

    @Test
    void rejectsBlankNameAndUnregisteredColumns() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ScreenerMetricRegistry registry = new ScreenerMetricRegistry();
        ScreenerSavedScreenService service = new ScreenerSavedScreenService(jdbc, new ObjectMapper(), registry,
                new ScreenerFilterCompiler(registry));

        assertThatThrownBy(() -> service.save(new SaveScreenRequest("  ", null,
                new ScreenDefinition(null, null, null, null, List.of(), false, null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Screen name is required");
        assertThatThrownBy(() -> service.save(new SaveScreenRequest("Bad column", null,
                new ScreenDefinition(null, null, null, null, List.of("market.cap"), false, null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported result column");
    }
}