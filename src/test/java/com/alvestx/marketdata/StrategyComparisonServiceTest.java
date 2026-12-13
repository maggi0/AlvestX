package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

class StrategyComparisonServiceTest {
    @Test
    void requiresMultipleDistinctStrategiesWithBoundedParameters() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StrategyComparisonService service = new StrategyComparisonService(jdbc);
        var duplicateStrategies = new StrategyComparisonService.StrategyComparisonRequest(List.of(
                new StrategyComparisonService.StrategySpec("Call OI", new BigDecimal("10"), 5),
                new StrategyComparisonService.StrategySpec(" call oi ", new BigDecimal("20"), 10)));

        assertThatIllegalArgumentException().isThrownBy(() -> service.compare(duplicateStrategies))
                .withMessageContaining("unique");
        assertThatIllegalArgumentException().isThrownBy(() -> service.compare(new StrategyComparisonService.StrategyComparisonRequest(List.of(
                new StrategyComparisonService.StrategySpec("Fast", new BigDecimal("10"), 0),
                new StrategyComparisonService.StrategySpec("Slow", new BigDecimal("20"), 10)))))
                .withMessageContaining("Holding sessions");
        verifyNoInteractions(jdbc);
    }

    @Test
    void evaluatesArchivedSignalsAcrossSecUniverseAndUsesOnePricePerSecurityDate() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AtomicReference<String> strategySql = new AtomicReference<>();
        doAnswer(invocation -> {
            strategySql.set(invocation.getArgument(0));
            RowMapper<?> mapper = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            return List.of(mapper.mapRow(resultSet, 0));
        }).when(jdbc).query(anyString(), any(RowMapper.class), any(Object[].class));
        doAnswer(invocation -> {
            ResultSetExtractor<?> extractor = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            when(resultSet.next()).thenReturn(true);
            return extractor.extractData(resultSet);
        }).when(jdbc).query(anyString(), any(ResultSetExtractor.class));

        StrategyComparisonService service = new StrategyComparisonService(jdbc);
        var strategies = new StrategyComparisonService.StrategyComparisonRequest(List.of(
                new StrategyComparisonService.StrategySpec("Call OI 10", new BigDecimal("10"), 5),
                new StrategyComparisonService.StrategySpec("Call OI 20", new BigDecimal("20"), 10)));

        service.compare(strategies);

        assertThat(strategySql.get()).contains("company.universe_source = 'SEC_EDGAR'", "price_series", "DISTINCT ON (security_id, observation_date)")
                .doesNotContain("watchlist_items");
    }

    @Test
    void supportsCombinedCollectedMetricsAndParameterizedOperators() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<String> strategySql = new ArrayList<>();
        List<List<Object>> parameters = new ArrayList<>();
        doAnswer(invocation -> {
            strategySql.add(invocation.getArgument(0));
            Object[] arguments = invocation.getArguments();
            parameters.add(List.of(arguments).subList(2, arguments.length));
            RowMapper<?> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(mock(java.sql.ResultSet.class), 0));
        }).when(jdbc).query(anyString(), any(RowMapper.class), any(Object[].class));
        doAnswer(invocation -> {
            ResultSetExtractor<?> extractor = invocation.getArgument(1);
            java.sql.ResultSet resultSet = mock(java.sql.ResultSet.class);
            when(resultSet.next()).thenReturn(true);
            return extractor.extractData(resultSet);
        }).when(jdbc).query(anyString(), any(ResultSetExtractor.class));

        var strategies = new StrategyComparisonService.StrategyComparisonRequest(List.of(
                new StrategyComparisonService.StrategySpec("Technical setup", List.of(
                        new StrategyComparisonService.SignalCondition("price.return_5d_percent", "GT", new BigDecimal("1.5"), null),
                        new StrategyComparisonService.SignalCondition("technical.sma20_distance_percent", "BETWEEN", BigDecimal.ZERO, new BigDecimal("10"))),
                        "AND", 5, null),
                new StrategyComparisonService.StrategySpec("Options or insider", List.of(
                        new StrategyComparisonService.SignalCondition("options.put_call_oi_ratio", "LTE", new BigDecimal("0.8"), null),
                        new StrategyComparisonService.SignalCondition("insider.reported_purchases_30d", "GTE", BigDecimal.ONE, null)),
                        "OR", 3, null)));

        new StrategyComparisonService(jdbc).compare(strategies);

        assertThat(strategySql).hasSize(2);
        assertThat(strategySql.getFirst()).contains("signals.return_5d_percent > ? AND signals.sma20_distance_percent BETWEEN ? AND ?");
        assertThat(strategySql.get(1)).contains("signals.put_call_oi_ratio <= ? OR signals.reported_purchases_30d >= ?");
        assertThat(parameters.getFirst()).containsExactly(new BigDecimal("1.5"), BigDecimal.ZERO,
                new BigDecimal("10"), 5);
        assertThat(parameters.get(1)).containsExactly(new BigDecimal("0.8"), BigDecimal.ONE, 3);
    }

    @Test
    void exposesSentimentAsUnavailableAndRejectsItBeforeQuerying() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StrategyComparisonService service = new StrategyComparisonService(jdbc);
        assertThat(service.metrics()).filteredOn(metric -> metric.id().equals("sentiment.news_score"))
                .singleElement().satisfies(metric -> assertThat(metric.available()).isFalse());
        var unsupported = new StrategyComparisonService.StrategyComparisonRequest(List.of(
                new StrategyComparisonService.StrategySpec("Sentiment", List.of(new StrategyComparisonService.SignalCondition(
                        "sentiment.news_score", "GT", BigDecimal.ZERO, null)), "AND", 5, null),
                new StrategyComparisonService.StrategySpec("Price", List.of(new StrategyComparisonService.SignalCondition(
                        "price.return_1d_percent", "GT", BigDecimal.ZERO, null)), "AND", 5, null)));

        assertThatIllegalArgumentException().isThrownBy(() -> service.compare(unsupported))
                .withMessageContaining("currently collected");
        verifyNoInteractions(jdbc);
    }
}