package com.alvestx.marketdata;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class StrategyComparisonService {
    private static final int MINIMUM_MATCHED_CONTRACTS = 3;
    private static final Map<String, SignalMetric> METRICS = metricDefinitions();
    private static final Map<String, String> METRIC_EXPRESSIONS = Map.of(
            "price.return_1d_percent", "signals.return_1d_percent",
            "price.return_5d_percent", "signals.return_5d_percent",
            "technical.sma20_distance_percent", "signals.sma20_distance_percent",
            "options.call_oi_change_percent", "signals.call_oi_change_percent",
            "options.put_call_oi_ratio", "signals.put_call_oi_ratio",
            "insider.reported_purchases_30d", "signals.reported_purchases_30d",
            "insider.reported_sales_30d", "signals.reported_sales_30d");
    private static final Set<String> OPERATORS = Set.of("GT", "GTE", "LT", "LTE", "EQ", "BETWEEN");
    private final JdbcTemplate jdbc;

    public StrategyComparisonService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public List<SignalMetric> metrics() { return List.copyOf(METRICS.values()); }

    public Comparison compare(StrategyComparisonRequest request) {
        List<StrategySpec> strategies = validate(request);
        int candidatePage = request.candidatePage() == null ? 0 : request.candidatePage();
        int candidatePageSize = request.candidatePageSize() == null ? 25 : request.candidatePageSize();
        if (candidatePage < 0 || candidatePage > 10_000) throw new IllegalArgumentException("Candidate page must be between 0 and 10000");
        if (candidatePageSize < 1 || candidatePageSize > 100) throw new IllegalArgumentException("Candidate page size must be between 1 and 100");
        List<StrategyResult> results = new ArrayList<>();
        for (StrategySpec strategy : strategies) results.add(run(strategy, candidatePage, candidatePageSize));
        return new Comparison(results, coverage(), MINIMUM_MATCHED_CONTRACTS,
                "Rules evaluate archived observations available on each signal date and combine their conditions with the selected AND/OR operator. " +
                "Daily returns use stored sessions; SMA20 distance requires 20 stored sessions. Options OI change compares matched selected contracts " +
                "with observations no more than 7 calendar days apart and requires at least 3 matched calls. Insider rules count reported Form 4 " +
                "P-code acquisitions or S-code dispositions filed by the signal date, over the prior 30 calendar days. Entry is the next stored " +
                "underlying close; exit is the close after the configured subsequent stored sessions. Returns are unadjusted underlying-share " +
                "price changes, not options P&L, transaction-cost-adjusted returns, or simulated portfolio returns.");
    }

    public StrategyCoverage coverage() {
        return jdbc.query("""
                SELECT COUNT(*) AS option_contracts,
                       COUNT(DISTINCT oi.security_id) FILTER (WHERE s.is_active=TRUE
                           AND c.universe_source='SEC_EDGAR' AND c.universe_status<>'INACTIVE') AS securities_with_options,
                       COUNT(DISTINCT oi.observation_date) AS observation_dates,
                       MIN(oi.observation_date) AS first_observation_date,
                       MAX(oi.observation_date) AS latest_observation_date,
                       (SELECT COUNT(*) FROM securities s JOIN companies c ON c.id=s.company_id
                        WHERE s.is_active=TRUE AND c.universe_source='SEC_EDGAR' AND c.universe_status<>'INACTIVE') AS active_universe_securities,
                       (SELECT COUNT(DISTINCT p.security_id) FROM daily_prices p
                        JOIN securities s ON s.id=p.security_id JOIN companies c ON c.id=s.company_id
                        WHERE p.close>0 AND s.is_active=TRUE AND c.universe_source='SEC_EDGAR'
                          AND c.universe_status<>'INACTIVE') AS securities_with_prices
                FROM option_open_interest_observations oi
                LEFT JOIN securities s ON s.id=oi.security_id
                LEFT JOIN companies c ON c.id=s.company_id
                """, rs -> {
            if (!rs.next()) return new StrategyCoverage(0, 0, 0, 0, null, null, 0);
            return new StrategyCoverage(rs.getLong("option_contracts"), rs.getLong("securities_with_options"),
                    rs.getLong("active_universe_securities"), rs.getLong("observation_dates"), localDate(rs.getDate("first_observation_date")),
                    localDate(rs.getDate("latest_observation_date")), rs.getLong("securities_with_prices"));
        });
    }

    private StrategyResult run(StrategySpec strategy, int candidatePage, int candidatePageSize) {
        String predicate = strategy.conditions().stream().map(this::conditionSql).collect(Collectors.joining(" " + strategy.conditionOperator() + " "));
        String sql = signalFeaturesCte() + """
                , signal_candidates AS (
                    SELECT signals.* FROM signal_features signals WHERE %s
                ), eligible AS (
                    SELECT security.ticker, signal.observation_date AS signal_date,
                           entry_price.observation_date AS entry_date, exit_price.observation_date AS exit_date,
                           100 * (exit_price.close - entry_price.close) / NULLIF(entry_price.close, 0) AS underlying_return_percent
                    FROM signal_candidates signal
                    JOIN securities security ON security.id = signal.security_id
                    JOIN LATERAL (
                        SELECT observation_date, close FROM price_series
                        WHERE security_id = signal.security_id AND observation_date > signal.observation_date AND close > 0
                        ORDER BY observation_date LIMIT 1
                    ) entry_price ON TRUE
                    JOIN LATERAL (
                        SELECT observation_date, close FROM price_series
                        WHERE security_id = signal.security_id AND observation_date >= entry_price.observation_date AND close > 0
                        ORDER BY observation_date OFFSET ? LIMIT 1
                    ) exit_price ON TRUE
                ), outcome_summary AS (
                    SELECT COUNT(*) AS completed_signals, COUNT(DISTINCT ticker) AS securities,
                           AVG(underlying_return_percent) AS average_return_percent,
                           percentile_cont(0.5) WITHIN GROUP (ORDER BY underlying_return_percent) AS median_return_percent,
                           100.0 * COUNT(*) FILTER (WHERE underlying_return_percent > 0) / NULLIF(COUNT(*), 0) AS win_rate_percent,
                           MIN(signal_date) AS first_signal_date, MAX(signal_date) AS latest_signal_date
                    FROM eligible
                ), latest_signals AS (
                    SELECT DISTINCT ON (security_id) * FROM signal_features
                    ORDER BY security_id, observation_date DESC
                ), matching AS (
                    SELECT signals.*, security.ticker, security.exchange, security.currency, company.legal_name
                    FROM latest_signals signals
                    JOIN securities security ON security.id = signals.security_id AND security.is_active = TRUE
                    JOIN companies company ON company.id = security.company_id
                        AND company.universe_source = 'SEC_EDGAR' AND company.universe_status <> 'INACTIVE'
                    WHERE %s
                ), candidate_count AS (
                    SELECT COUNT(*) AS qualifying_stocks FROM matching
                ), candidate_page AS (
                    SELECT * FROM matching ORDER BY ticker LIMIT ? OFFSET ?
                )
                SELECT outcome_summary.completed_signals, outcome_summary.securities,
                       outcome_summary.average_return_percent, outcome_summary.median_return_percent,
                       outcome_summary.win_rate_percent, outcome_summary.first_signal_date,
                       outcome_summary.latest_signal_date, candidate_count.qualifying_stocks,
                       candidate_page.security_id, candidate_page.ticker, candidate_page.exchange, candidate_page.currency,
                       candidate_page.legal_name, candidate_page.observation_date, candidate_page.close,
                       candidate_page.return_1d_percent, candidate_page.return_5d_percent,
                       candidate_page.sma20_distance_percent, candidate_page.call_oi_change_percent,
                       candidate_page.put_call_oi_ratio, candidate_page.reported_purchases_30d,
                       candidate_page.reported_sales_30d
                FROM outcome_summary CROSS JOIN candidate_count
                LEFT JOIN candidate_page ON TRUE
                ORDER BY candidate_page.ticker
                """.formatted(predicate, predicate);
        List<Object> parameters = conditionParameters(strategy);
        parameters.add(strategy.holdingSessions());
        parameters.addAll(conditionParameters(strategy));
        parameters.add(candidatePageSize);
        parameters.add(candidatePage * candidatePageSize);
        List<CandidateRow> candidateRows = jdbc.query(sql, (rs, row) -> {
            long total = rs.getLong("qualifying_stocks");
            StrategySummary summary = new StrategySummary(rs.getLong("completed_signals"), rs.getLong("securities"),
                    rs.getBigDecimal("average_return_percent"), rs.getBigDecimal("median_return_percent"),
                    rs.getBigDecimal("win_rate_percent"), localDate(rs.getDate("first_signal_date")),
                    localDate(rs.getDate("latest_signal_date")));
            if (rs.getObject("security_id") == null) return new CandidateRow(summary, total, null);
            Map<String, BigDecimal> values = new LinkedHashMap<>();
            values.put("price.return_1d_percent", rs.getBigDecimal("return_1d_percent"));
            values.put("price.return_5d_percent", rs.getBigDecimal("return_5d_percent"));
            values.put("technical.sma20_distance_percent", rs.getBigDecimal("sma20_distance_percent"));
            values.put("options.call_oi_change_percent", rs.getBigDecimal("call_oi_change_percent"));
            values.put("options.put_call_oi_ratio", rs.getBigDecimal("put_call_oi_ratio"));
            values.put("insider.reported_purchases_30d", rs.getBigDecimal("reported_purchases_30d"));
            values.put("insider.reported_sales_30d", rs.getBigDecimal("reported_sales_30d"));
            StrategyCandidate candidate = new StrategyCandidate(rs.getLong("security_id"), rs.getString("ticker"),
                    rs.getString("exchange"), rs.getString("legal_name"), rs.getString("currency"), localDate(rs.getDate("observation_date")),
                    rs.getBigDecimal("close"), Collections.unmodifiableMap(values));
            return new CandidateRow(summary, total, candidate);
        }, parameters.toArray());
        StrategySummary summary = candidateRows.getFirst().summary();
        long qualifyingStockCount = candidateRows.getFirst().qualifyingStockCount();
        List<StrategyCandidate> qualifyingStocks = candidateRows.stream().map(CandidateRow::candidate)
                .filter(candidate -> candidate != null).toList();
        return new StrategyResult(strategy.name(), strategy.conditions(), strategy.conditionOperator(), strategy.holdingSessions(),
                summary.completedSignals(), summary.securities(), summary.averageReturnPercent(), summary.medianReturnPercent(),
                summary.winRatePercent(), summary.firstSignalDate(), summary.latestSignalDate(), qualifyingStockCount,
                candidatePage, candidatePageSize, qualifyingStocks);
    }

    private String signalFeaturesCte() {
        return """
                WITH price_series AS (
                    SELECT DISTINCT ON (security_id, observation_date) security_id, observation_date, close
                    FROM daily_prices WHERE close > 0
                    ORDER BY security_id, observation_date,
                        CASE provider WHEN 'TIINGO' THEN 0 WHEN 'ALPACA' THEN 1 ELSE 2 END, retrieved_at DESC
                ), price_window AS (
                    SELECT p.*,
                           LAG(close, 1) OVER (PARTITION BY security_id ORDER BY observation_date) AS previous_close,
                           LAG(close, 5) OVER (PARTITION BY security_id ORDER BY observation_date) AS close_five_sessions_ago,
                           AVG(close) OVER (PARTITION BY security_id ORDER BY observation_date ROWS BETWEEN 19 PRECEDING AND CURRENT ROW) AS sma20,
                           COUNT(*) OVER (PARTITION BY security_id ORDER BY observation_date ROWS BETWEEN 19 PRECEDING AND CURRENT ROW) AS sma20_samples
                    FROM price_series p
                ), price_features AS (
                    SELECT *, 100 * (close - previous_close) / NULLIF(previous_close, 0) AS return_1d_percent,
                           100 * (close - close_five_sessions_ago) / NULLIF(close_five_sessions_ago, 0) AS return_5d_percent,
                           CASE WHEN sma20_samples = 20 THEN 100 * (close - sma20) / NULLIF(sma20, 0) END AS sma20_distance_percent
                    FROM price_window
                ), oi_contract_history AS (
                    SELECT oi.security_id, oi.option_contract_id, oi.observation_date, oi.open_interest,
                           contract.option_type,
                           LAG(oi.open_interest) OVER (PARTITION BY oi.provider, oi.option_contract_id ORDER BY oi.observation_date) AS previous_open_interest,
                           LAG(oi.observation_date) OVER (PARTITION BY oi.provider, oi.option_contract_id ORDER BY oi.observation_date) AS previous_date
                    FROM option_open_interest_observations oi
                    JOIN option_contracts contract ON contract.id = oi.option_contract_id
                ), oi_daily AS (
                    SELECT security_id, observation_date,
                           COUNT(*) FILTER (WHERE option_type = 'call' AND previous_open_interest IS NOT NULL
                               AND observation_date - previous_date BETWEEN 1 AND 7) AS matched_call_contracts,
                           SUM(open_interest) FILTER (WHERE option_type = 'call' AND previous_open_interest IS NOT NULL
                               AND observation_date - previous_date BETWEEN 1 AND 7) AS matched_call_open_interest,
                           SUM(previous_open_interest) FILTER (WHERE option_type = 'call' AND previous_open_interest IS NOT NULL
                               AND observation_date - previous_date BETWEEN 1 AND 7) AS prior_matched_call_open_interest,
                           SUM(open_interest) FILTER (WHERE option_type = 'call') AS call_open_interest,
                           SUM(open_interest) FILTER (WHERE option_type = 'put') AS put_open_interest
                    FROM oi_contract_history
                    GROUP BY security_id, observation_date
                ), oi_features AS (
                    SELECT *, CASE WHEN matched_call_contracts >= %d AND prior_matched_call_open_interest > 0
                               THEN 100 * (matched_call_open_interest - prior_matched_call_open_interest) /
                                   NULLIF(prior_matched_call_open_interest, 0) END AS call_oi_change_percent,
                           put_open_interest / NULLIF(call_open_interest, 0) AS put_call_oi_ratio
                    FROM oi_daily
                ), signal_features AS (
                    SELECT price.security_id, price.observation_date, price.close,
                           price.return_1d_percent, price.return_5d_percent, price.sma20_distance_percent,
                           oi.call_oi_change_percent, oi.put_call_oi_ratio,
                           insider.reported_purchases_30d, insider.reported_sales_30d
                    FROM price_features price
                    JOIN securities security ON security.id = price.security_id AND security.is_active = TRUE
                    JOIN companies company ON company.id = security.company_id
                        AND company.universe_source = 'SEC_EDGAR' AND company.universe_status <> 'INACTIVE'
                    LEFT JOIN LATERAL (
                        SELECT call_oi_change_percent, put_call_oi_ratio
                        FROM oi_features
                        WHERE security_id = price.security_id AND observation_date <= price.observation_date
                          AND observation_date >= price.observation_date - 7
                        ORDER BY observation_date DESC LIMIT 1
                    ) oi ON TRUE
                    LEFT JOIN LATERAL (
                        SELECT CASE WHEN COUNT(*) > 0 THEN COUNT(*) FILTER (WHERE insider_txn.transaction_code = 'P'
                                   AND insider_txn.acquired_disposed = 'A') END AS reported_purchases_30d,
                               CASE WHEN COUNT(*) > 0 THEN COUNT(*) FILTER (WHERE insider_txn.transaction_code = 'S'
                                   AND insider_txn.acquired_disposed = 'D') END AS reported_sales_30d
                        FROM insider_transactions insider_txn
                        JOIN sec_filings filing ON filing.id = insider_txn.filing_id
                        WHERE filing.company_id = company.id AND filing.form_type IN ('4', '4/A', 'FORM 4', 'FORM 4/A')
                          AND filing.filed_at <= price.observation_date
                          AND insider_txn.transaction_date BETWEEN price.observation_date - 30 AND price.observation_date
                    ) insider ON TRUE
                )
                """.formatted(MINIMUM_MATCHED_CONTRACTS);
    }

    private static List<Object> conditionParameters(StrategySpec strategy) {
        List<Object> parameters = new ArrayList<>();
        for (SignalCondition condition : strategy.conditions()) {
            parameters.add(condition.value());
            if ("BETWEEN".equals(condition.operator())) parameters.add(condition.valueTo());
        }
        return parameters;
    }

    private String conditionSql(SignalCondition condition) {
        String expression = METRIC_EXPRESSIONS.get(condition.metric());
        if (expression == null) throw new IllegalArgumentException("Unsupported strategy metric: " + condition.metric());
        return switch (condition.operator()) {
            case "GT" -> expression + " > ?";
            case "GTE" -> expression + " >= ?";
            case "LT" -> expression + " < ?";
            case "LTE" -> expression + " <= ?";
            case "EQ" -> expression + " = ?";
            case "BETWEEN" -> expression + " BETWEEN ? AND ?";
            default -> throw new IllegalArgumentException("Unsupported strategy condition operator: " + condition.operator());
        };
    }

    private static List<StrategySpec> validate(StrategyComparisonRequest request) {
        if (request == null || request.strategies() == null || request.strategies().size() < 2 || request.strategies().size() > 6) {
            throw new IllegalArgumentException("Compare between 2 and 6 strategy definitions");
        }
        Set<String> names = new HashSet<>();
        List<StrategySpec> validStrategies = new ArrayList<>();
        for (StrategySpec strategy : request.strategies()) {
            if (strategy == null || strategy.name() == null || strategy.name().isBlank() || strategy.name().trim().length() > 80) {
                throw new IllegalArgumentException("Each strategy needs a name of 1 to 80 characters");
            }
            if (!names.add(strategy.name().trim().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Strategy names must be unique");
            }
            String operator = strategy.conditionOperator() == null ? "AND" : strategy.conditionOperator().trim().toUpperCase(Locale.ROOT);
            if (!Set.of("AND", "OR").contains(operator)) throw new IllegalArgumentException("Condition operator must be AND or OR");
            List<SignalCondition> conditions = strategy.conditions();
            if ((conditions == null || conditions.isEmpty()) && strategy.minimumCallOpenInterestIncreasePercent() != null) {
                conditions = List.of(new SignalCondition("options.call_oi_change_percent", "GTE",
                        strategy.minimumCallOpenInterestIncreasePercent(), null));
            }
            if (conditions == null || conditions.isEmpty() || conditions.size() > 8) {
                throw new IllegalArgumentException("Each strategy needs between 1 and 8 conditions");
            }
            List<SignalCondition> normalizedConditions = new ArrayList<>();
            for (SignalCondition condition : conditions) normalizedConditions.add(validateCondition(condition));
            if (strategy.holdingSessions() == null || strategy.holdingSessions() < 1 || strategy.holdingSessions() > 60) {
                throw new IllegalArgumentException("Holding sessions must be between 1 and 60");
            }
            validStrategies.add(new StrategySpec(strategy.name().trim(), List.copyOf(normalizedConditions), operator,
                    strategy.holdingSessions(), null));
        }
        return List.copyOf(validStrategies);
    }

    private static SignalCondition validateCondition(SignalCondition condition) {
        if (condition == null || condition.metric() == null || !METRICS.containsKey(condition.metric()) ||
                !METRICS.get(condition.metric()).available()) {
            throw new IllegalArgumentException("Choose a currently collected strategy metric");
        }
        String operator = condition.operator() == null ? "" : condition.operator().trim().toUpperCase(Locale.ROOT);
        if (!OPERATORS.contains(operator)) throw new IllegalArgumentException("Unsupported strategy condition operator");
        if (condition.value() == null || condition.value().abs().compareTo(new BigDecimal("1000000000000")) > 0) {
            throw new IllegalArgumentException("Condition value is required and must be within the supported numeric range");
        }
        if ("BETWEEN".equals(operator)) {
            if (condition.valueTo() == null || condition.valueTo().abs().compareTo(new BigDecimal("1000000000000")) > 0 ||
                    condition.value().compareTo(condition.valueTo()) > 0) {
                throw new IllegalArgumentException("BETWEEN requires an upper value greater than or equal to the lower value");
            }
        } else if (condition.valueTo() != null) {
            throw new IllegalArgumentException("Only BETWEEN conditions accept an upper value");
        }
        return new SignalCondition(condition.metric(), operator, condition.value(), condition.valueTo());
    }

    private static Map<String, SignalMetric> metricDefinitions() {
        Map<String, SignalMetric> metrics = new LinkedHashMap<>();
        addMetric(metrics, "price.return_1d_percent", "1-session return", "Price & technical", "%", true,
                "Change from the prior stored daily close; uses stored-session observations.");
        addMetric(metrics, "price.return_5d_percent", "5-session return", "Price & technical", "%", true,
                "Change from the close five stored sessions earlier.");
        addMetric(metrics, "technical.sma20_distance_percent", "Distance from 20-session average", "Price & technical", "%", true,
                "Current close relative to the simple average of the latest 20 stored closes.");
        addMetric(metrics, "options.call_oi_change_percent", "Call open-interest change", "Options", "%", true,
                "Provider-reported change across matched selected call contracts; requires at least 3 matched contracts.");
        addMetric(metrics, "options.put_call_oi_ratio", "Put/call open-interest ratio", "Options", "ratio", true,
                "Provider-reported put OI divided by call OI across selected contracts.");
        addMetric(metrics, "insider.reported_purchases_30d", "Reported Form 4 P-code acquisitions", "Insider activity", "transactions", true,
                "Reported acquired transactions with Form 4 code P, filed by the signal date in the prior 30 calendar days.");
        addMetric(metrics, "insider.reported_sales_30d", "Reported Form 4 S-code dispositions", "Insider activity", "transactions", true,
                "Reported disposed transactions with Form 4 code S, filed by the signal date in the prior 30 calendar days.");
        addMetric(metrics, "sentiment.news_score", "Market/news sentiment", "Sentiment", "score", false,
                "Unavailable: no market-sentiment provider data is currently collected.");
        return Collections.unmodifiableMap(metrics);
    }

    private static void addMetric(Map<String, SignalMetric> metrics, String id, String label, String category,
            String unit, boolean available, String description) {
        metrics.put(id, new SignalMetric(id, label, category, unit, available, description));
    }

    private static LocalDate localDate(Date value) { return value == null ? null : value.toLocalDate(); }

    public record StrategyComparisonRequest(List<StrategySpec> strategies, Integer candidatePage, Integer candidatePageSize) {
        public StrategyComparisonRequest(List<StrategySpec> strategies) { this(strategies, 0, 25); }
    }
    public record StrategySpec(String name, List<SignalCondition> conditions, String conditionOperator, Integer holdingSessions,
            BigDecimal minimumCallOpenInterestIncreasePercent) {
        public StrategySpec(String name, BigDecimal minimumCallOpenInterestIncreasePercent, Integer holdingSessions) {
            this(name, null, "AND", holdingSessions, minimumCallOpenInterestIncreasePercent);
        }
    }
    public record SignalCondition(String metric, String operator, BigDecimal value, BigDecimal valueTo) { }
    public record SignalMetric(String id, String label, String category, String unit, boolean available, String description) { }
    private record StrategySummary(long completedSignals, long securities, BigDecimal averageReturnPercent,
            BigDecimal medianReturnPercent, BigDecimal winRatePercent, LocalDate firstSignalDate, LocalDate latestSignalDate) { }
    private record CandidateRow(StrategySummary summary, long qualifyingStockCount, StrategyCandidate candidate) { }
    public record StrategyCandidate(long securityId, String ticker, String exchange, String companyName, String currency, LocalDate signalDate,
            BigDecimal latestClose, Map<String, BigDecimal> signalValues) { }
    public record StrategyResult(String name, List<SignalCondition> conditions, String conditionOperator, int holdingSessions,
            long completedSignals, long securities, BigDecimal averageUnderlyingReturnPercent,
            BigDecimal medianUnderlyingReturnPercent, BigDecimal winRatePercent,
            LocalDate firstSignalDate, LocalDate latestSignalDate, long qualifyingStockCount, int candidatePage,
            int candidatePageSize, List<StrategyCandidate> qualifyingStocks) { }
    public record StrategyCoverage(long contractObservations, long securitiesWithOptions, long activeUniverseSecurities, long observationDates,
            LocalDate firstObservationDate, LocalDate latestObservationDate, long securitiesWithPrices) { }
    public record Comparison(List<StrategyResult> results, StrategyCoverage coverage, int minimumMatchedContracts,
            String methodology) { }
}