package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.alvestx.marketdata.provider.AlpacaOptionsDataProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

class AlpacaOptionsCollectionServiceRetryTest {
    @Test
    void collectorTargetsTheActiveSecUniverseRatherThanOnlyWatchlistRows() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AlpacaOptionsDataProvider provider = mock(AlpacaOptionsDataProvider.class);
        IngestionAuditService audit = mock(IngestionAuditService.class);
        java.util.concurrent.atomic.AtomicReference<String> selectionSql = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Object[]> selectionParameters = new java.util.concurrent.atomic.AtomicReference<>();
        boolean[] underlyingPriceStored = {false};
        LocalDate targetDate = LocalDate.of(2026, 12, 7);
        when(provider.isConfigured()).thenReturn(true);
        when(provider.contracts("NVDA", "2026-12-14", "2027-03-07")).thenReturn(List.of());
        when(provider.underlyingDailyBar("NVDA", targetDate.toString())).thenReturn(
                new ObjectMapper().readTree("{\"t\":\"2026-12-07T21:00:00Z\",\"o\":245,\"h\":252,\"l\":244,\"c\":250,\"v\":123456}"));
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            if (sql.contains("FROM securities s JOIN companies c")) {
                selectionSql.set(sql);
                Object[] invocationArguments = invocation.getArguments();
                Object[] parameters = invocationArguments.length == 3 && invocationArguments[2] instanceof Object[] values
                        ? values : java.util.Arrays.copyOfRange(invocationArguments, 2, invocationArguments.length);
                selectionParameters.set(parameters);
                when(resultSet.getLong(1)).thenReturn(44L);
                when(resultSet.getString(2)).thenReturn("NVDA");
                when(resultSet.getString(3)).thenReturn("USD");
            } else {
                when(resultSet.getDate(1)).thenReturn(Date.valueOf(targetDate));
            }
            return List.of(mapper.mapRow(resultSet, 0));
        }).when(jdbc).query(anyString(), any(RowMapper.class), any(Object[].class));
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            ResultSetExtractor<?> extractor = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            when(resultSet.next()).thenReturn(false);
            return extractor.extractData(resultSet);
        }).when(jdbc).query(anyString(), any(ResultSetExtractor.class), any(Object[].class));
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("INSERT INTO daily_prices")) underlyingPriceStored[0] = true;
            return 1;
        }).when(jdbc).update(anyString(), any(Object[].class));

        AlpacaOptionsCollectionService service = new AlpacaOptionsCollectionService(jdbc, provider,
                new UsEquityTradingCalendar(), audit, new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-08T02:00:00Z"), ZoneOffset.UTC),
                Duration.ofHours(5), 7, 90, 0.20, 80, 100, Duration.ofHours(1), 10_000, 30);
        service.collect();

        assertThat(selectionSql.get()).contains("c.universe_source='SEC_EDGAR'", "LIMIT ?")
                .doesNotContain("watchlist_items");
        assertThat(selectionParameters.get()).containsExactly(
                Date.valueOf(targetDate), Date.valueOf(targetDate.minusDays(30)), 10_000L,
                Date.valueOf(targetDate), Date.valueOf(targetDate), 3600L, Date.valueOf(targetDate.minusDays(7)),
                Date.valueOf(targetDate), 3600L, 10_000L, Date.valueOf(targetDate.minusDays(7)), Date.valueOf(targetDate), 100);
        assertThat(underlyingPriceStored[0]).isTrue();
        verify(provider).underlyingDailyBar("NVDA", targetDate.toString());
        verify(provider).contracts("NVDA", "2026-12-14", "2027-03-07");
    }

    @Test
    void filtersSecuritiesAtTheMinimumDailyVolumeBeforeRequestingOptions() throws Exception {
        LocalDate targetDate = LocalDate.of(2026, 12, 7);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AlpacaOptionsDataProvider provider = mock(AlpacaOptionsDataProvider.class);
        IngestionAuditService audit = mock(IngestionAuditService.class);
        boolean[] filteredStateWritten = {false};
        when(provider.isConfigured()).thenReturn(true);
        when(audit.start("ALPACA", "eod-options-" + targetDate)).thenReturn(110L);
        when(provider.underlyingDailyBar("LOW", targetDate.toString())).thenReturn(
                new ObjectMapper().readTree("{\"t\":\"2026-12-07T21:00:00Z\",\"o\":10,\"h\":11,\"l\":9,\"c\":10,\"v\":10000}"));

        doAnswer(invocation -> {
            RowMapper<?> rowMapper = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            when(resultSet.getLong(1)).thenReturn(12L);
            when(resultSet.getString(2)).thenReturn("LOW");
            when(resultSet.getString(3)).thenReturn("USD");
            return List.of(rowMapper.mapRow(resultSet, 0));
        }).when(jdbc).query(anyString(), any(RowMapper.class), any(Object[].class));
        doAnswer(invocation -> {
            RowMapper<LocalDate> rowMapper = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            when(resultSet.getDate(1)).thenReturn(Date.valueOf(targetDate));
            return List.of(rowMapper.mapRow(resultSet, 0));
        }).when(jdbc).query(contains("SELECT observation_date FROM eod_provider_collection_state"), any(RowMapper.class), any(Object[].class));
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            ResultSetExtractor<?> extractor = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            if (sql.startsWith("SELECT status FROM eod_provider_collection_state")) {
                when(resultSet.next()).thenReturn(true);
            }
            return extractor.extractData(resultSet);
        }).when(jdbc).query(anyString(), any(ResultSetExtractor.class), any(Object[].class));
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Object[] invocationArguments = invocation.getArguments();
            Object[] arguments = invocationArguments.length == 2 && invocationArguments[1] instanceof Object[] values
                    ? values : java.util.Arrays.copyOfRange(invocationArguments, 1, invocationArguments.length);
            if (sql.contains("INSERT INTO eod_provider_collection_state") && java.util.Arrays.asList(arguments).contains("FILTERED"))
                filteredStateWritten[0] = true;
            return 1;
        }).when(jdbc).update(anyString(), any(Object[].class));

        AlpacaOptionsCollectionService service = new AlpacaOptionsCollectionService(jdbc, provider,
                new UsEquityTradingCalendar(), audit, new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-08T02:00:00Z"), ZoneOffset.UTC),
                Duration.ofHours(5), 7, 90, 0.20, 80, 100, Duration.ofHours(1), 10_000, 30);
        service.collect();

        verify(provider).underlyingDailyBar("LOW", targetDate.toString());
        verify(provider, never()).contracts(anyString(), anyString(), anyString());
        assertThat(filteredStateWritten[0]).isTrue();
        verify(audit).finish(eq(110L), eq("SUCCEEDED"), eq(1), eq(0), anyString());
    }

    @Test
    void retriesARecentDatePreviouslyMarkedNoData() throws Exception {
        LocalDate targetDate=LocalDate.of(2026,12,7);
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        AlpacaOptionsDataProvider provider=mock(AlpacaOptionsDataProvider.class);
        IngestionAuditService audit=mock(IngestionAuditService.class);
        when(provider.isConfigured()).thenReturn(true);
        when(provider.historicalBarsFeedType()).thenReturn("not_reported");
        when(provider.tradingHost()).thenReturn("paper-api.alpaca.markets");
        when(provider.contracts("AAPL","2026-12-14","2027-03-07")).thenReturn(List.of());
        when(audit.start("ALPACA","eod-options-"+targetDate)).thenReturn(105L);

        doAnswer(invocation->{
            RowMapper<?> mapper=invocation.getArgument(1);
            java.sql.ResultSet resultSet=mock(java.sql.ResultSet.class);
            when(resultSet.getLong(1)).thenReturn(1L);
            when(resultSet.getString(2)).thenReturn("AAPL");
            return List.of(mapper.mapRow(resultSet,0));
        }).when(jdbc).query(anyString(),any(RowMapper.class),any(Object[].class));
        doAnswer(invocation->{
            RowMapper<LocalDate> mapper=invocation.getArgument(1);
            java.sql.ResultSet resultSet=mock(java.sql.ResultSet.class);
            when(resultSet.getDate(1)).thenReturn(Date.valueOf(targetDate));
            return List.of(mapper.mapRow(resultSet,0));
        }).when(jdbc).query(contains("SELECT observation_date FROM eod_provider_collection_state"),any(RowMapper.class),any(Object[].class));
        doAnswer(invocation->{
            String sql=invocation.getArgument(0);
            ResultSetExtractor<?> extractor=invocation.getArgument(1);
            java.sql.ResultSet resultSet=mock(java.sql.ResultSet.class);
            when(resultSet.next()).thenReturn(true);
            if(sql.startsWith("SELECT status FROM eod_provider_collection_state")) {
                when(resultSet.getString(1)).thenReturn("NO_DATA");
            } else {
                when(resultSet.getBigDecimal(1)).thenReturn(new BigDecimal("250.00"));
                when(resultSet.getDate(2)).thenReturn(Date.valueOf(targetDate));
                when(resultSet.getBigDecimal(3)).thenReturn(new BigDecimal("123456"));
            }
            return extractor.extractData(resultSet);
        }).when(jdbc).query(anyString(),any(ResultSetExtractor.class),any(Object[].class));

        AlpacaOptionsCollectionService service=new AlpacaOptionsCollectionService(jdbc,provider,new UsEquityTradingCalendar(),audit,
                new ObjectMapper(),Clock.fixed(Instant.parse("2026-12-08T02:00:00Z"),ZoneOffset.UTC),Duration.ofHours(5),7,90,0.20,80,100,Duration.ofHours(1),10_000,30);
        service.collect();

        verify(provider).contracts("AAPL","2026-12-14","2027-03-07");
    }

    @Test
    void requiresCompleteProviderReportedOptionBars() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var complete = mapper.readTree("{\"t\":\"2026-12-07T21:00:00Z\",\"o\":2,\"h\":3,\"l\":1,\"c\":2.5,\"v\":10}");
        var missingVolume = mapper.readTree("{\"t\":\"2026-12-07T21:00:00Z\",\"o\":2,\"h\":3,\"l\":1,\"c\":2.5}");

        assertThat(AlpacaOptionsCollectionService.hasCompleteOptionBar(complete)).isTrue();
        assertThat(AlpacaOptionsCollectionService.hasCompleteOptionBar(missingVolume)).isFalse();
    }

    @Test
    void bindsEveryOptionObservationInsertParameter() throws Exception {
        LocalDate targetDate=LocalDate.of(2026,12,7);
        String symbol="AAPL261214C00250000";
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        AlpacaOptionsDataProvider provider=mock(AlpacaOptionsDataProvider.class);
        IngestionAuditService audit=mock(IngestionAuditService.class);
        ObjectMapper mapper=new ObjectMapper();
        var contract=mapper.readTree("""
                {"symbol":"AAPL261214C00250000","type":"call","strike_price":"250","expiration_date":"2026-12-14",
                 "status":"active","style":"american","multiplier":"100","open_interest":100,"open_interest_date":"2026-12-06"}
                """);
        var bar=mapper.readTree("""
                {"t":"2026-12-07T05:00:00Z","o":2,"h":3,"l":1,"c":2.5,"v":10,"n":2,"vw":2.25}
                """);
        when(provider.isConfigured()).thenReturn(true);
        when(provider.historicalBarsFeedType()).thenReturn("not_reported");
        when(provider.tradingHost()).thenReturn("paper-api.alpaca.markets");
        when(provider.contracts("AAPL","2026-12-14","2027-03-07")).thenReturn(List.of(contract));
        when(provider.dailyBars(List.of(symbol),targetDate.toString())).thenReturn(Map.of(symbol,bar));
        when(audit.start("ALPACA","eod-options-"+targetDate)).thenReturn(106L);
        doReturn(1L).when(jdbc).queryForObject(anyString(),eq(Long.class),any(Object[].class));

        doAnswer(invocation->{
            RowMapper<?> rowMapper=invocation.getArgument(1);
            java.sql.ResultSet resultSet=mock(java.sql.ResultSet.class);
            when(resultSet.getLong(1)).thenReturn(1L);
            when(resultSet.getString(2)).thenReturn("AAPL");
            return List.of(rowMapper.mapRow(resultSet,0));
        }).when(jdbc).query(anyString(),any(RowMapper.class),any(Object[].class));
        doAnswer(invocation->{
            RowMapper<LocalDate> rowMapper=invocation.getArgument(1);
            java.sql.ResultSet resultSet=mock(java.sql.ResultSet.class);
            when(resultSet.getDate(1)).thenReturn(Date.valueOf(targetDate));
            return List.of(rowMapper.mapRow(resultSet,0));
        }).when(jdbc).query(contains("SELECT observation_date FROM eod_provider_collection_state"),any(RowMapper.class),any(Object[].class));
        doAnswer(invocation->{
            String sql=invocation.getArgument(0);
            ResultSetExtractor<?> extractor=invocation.getArgument(1);
            java.sql.ResultSet resultSet=mock(java.sql.ResultSet.class);
            when(resultSet.next()).thenReturn(true);
            if(sql.startsWith("SELECT status FROM eod_provider_collection_state")) {
                when(resultSet.getString(1)).thenReturn("FAILED");
            } else {
                when(resultSet.getBigDecimal(1)).thenReturn(new BigDecimal("250.00"));
                when(resultSet.getDate(2)).thenReturn(Date.valueOf(targetDate));
                when(resultSet.getBigDecimal(3)).thenReturn(new BigDecimal("123456"));
            }
            return extractor.extractData(resultSet);
        }).when(jdbc).query(anyString(),any(ResultSetExtractor.class),any(Object[].class));
        boolean[] observationInsertValidated={false};
        boolean[] openInterestArchiveValidated={false};
        doAnswer(invocation->{
            String sql=invocation.getArgument(0);
            if(sql.contains("INSERT INTO option_daily_observations")) {
                observationInsertValidated[0]=true;
                Object[] invocationArguments=invocation.getArguments();
                Object[] arguments=invocationArguments.length==2&&invocationArguments[1] instanceof Object[] values
                        ?values:java.util.Arrays.copyOfRange(invocationArguments,1,invocationArguments.length);
                assertThat(sql.chars().filter(character->character=='?').count()).isEqualTo(arguments.length);
                assertThat(arguments).hasSize(30);
            }
            if(sql.contains("INSERT INTO option_open_interest_observations")) {
                openInterestArchiveValidated[0]=true;
                Object[] invocationArguments=invocation.getArguments();
                Object[] arguments=invocationArguments.length==2&&invocationArguments[1] instanceof Object[] values
                        ?values:java.util.Arrays.copyOfRange(invocationArguments,1,invocationArguments.length);
                assertThat(sql.chars().filter(character->character=='?').count()).isEqualTo(arguments.length);
                assertThat(arguments).containsExactly(Date.valueOf(LocalDate.of(2026,12,6)), 100L, symbol);
            }
            return 1;
        }).when(jdbc).update(anyString(),any(Object[].class));

        AlpacaOptionsCollectionService service=new AlpacaOptionsCollectionService(jdbc,provider,new UsEquityTradingCalendar(),audit,
                mapper,Clock.fixed(Instant.parse("2026-12-08T02:00:00Z"),ZoneOffset.UTC),Duration.ofHours(5),7,90,0.20,80,100,Duration.ofHours(1),10_000,30);
        service.collect();

        assertThat(observationInsertValidated[0]).isTrue();
        assertThat(openInterestArchiveValidated[0]).isTrue();
        verify(audit).finish(106L,"SUCCEEDED",1,1,"");
    }
}