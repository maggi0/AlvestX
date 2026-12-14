package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alvestx.marketdata.provider.AlpacaOptionsDataProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class AlpacaMarketWidePriceCollectionServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LocalDate targetDate = LocalDate.of(2026, 12, 7);

    @Test
    void storesValidMarketWideBarsWithIexFeedAndRawPriceProvenance() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AlpacaOptionsDataProvider provider = mock(AlpacaOptionsDataProvider.class);
        IngestionAuditService audit = mock(IngestionAuditService.class);
        when(provider.isConfigured()).thenReturn(true);
        when(provider.stockBarsFeedType()).thenReturn("iex");
        when(provider.stockDailyBars(List.of("AAPL"), targetDate.toString())).thenReturn(Map.of("AAPL",
                mapper.readTree("{\"t\":\"2026-12-07T21:00:00Z\",\"o\":10,\"h\":12,\"l\":9,\"c\":11,\"v\":100}")));
        when(audit.start("ALPACA", "market-wide-iex-daily-prices-" + targetDate)).thenReturn(120L);
        when(jdbc.batchUpdate(contains("INSERT INTO daily_prices"), anyList())).thenReturn(new int[]{1});
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> rowMapper = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            when(resultSet.getLong("id")).thenReturn(17L);
            when(resultSet.getString("ticker")).thenReturn("AAPL");
            when(resultSet.getString("currency")).thenReturn("USD");
            return List.of(rowMapper.mapRow(resultSet, 0));
        }).when(jdbc).query(contains("FROM securities s JOIN companies c"), any(RowMapper.class), any(Object[].class));

        service(jdbc, provider, audit).collectLatest();

        ArgumentCaptor<List<Object[]>> values = ArgumentCaptor.forClass(List.class);
        verify(jdbc).batchUpdate(contains("market_data_feed"), values.capture());
        assertThat(values.getValue()).hasSize(1);
        assertThat(values.getValue().getFirst()[9].toString()).contains("\"feed\":\"iex\"", "\"adjustment\":\"raw\"");
        verify(provider).stockDailyBars(List.of("AAPL"), targetDate.toString());
        verify(audit).finish(120L, "SUCCEEDED", 1, 1, "");
    }

    @Test
    void enforcesConfiguredBackfillRangeBeforeCreatingAJob() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AlpacaOptionsDataProvider provider = mock(AlpacaOptionsDataProvider.class);
        when(provider.isConfigured()).thenReturn(true);
        var service = service(jdbc, provider, mock(IngestionAuditService.class));

        assertThatThrownBy(() -> service.enqueueBackfill(new AlpacaMarketWidePriceCollectionService.BackfillRequest(
                LocalDate.of(2025, 12, 1), targetDate)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("configured maximum");
        verifyNoInteractions(jdbc);
    }

    private AlpacaMarketWidePriceCollectionService service(JdbcTemplate jdbc, AlpacaOptionsDataProvider provider,
            IngestionAuditService audit) {
        return new AlpacaMarketWidePriceCollectionService(jdbc, provider, audit, mapper,
                new UsEquityTradingCalendar(), Clock.fixed(Instant.parse("2026-12-08T02:00:00Z"), ZoneOffset.UTC),
                Duration.ofHours(5), Duration.ofHours(6), 12000, 100, 365);
    }

}