package com.alvestx.marketdata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class SecFinancialMetricService {
    private static final String CONFLICT = "CONFLICTING_MAPPING";
    private static final String REPORTED = "PROVIDER_REPORTED";
    private static final Map<String, MetricDefinition> DEFINITIONS = definitions();
    private final JdbcTemplate jdbc;
    private final SecFinancialMetricMappings mappings;
    private final ObjectMapper objectMapper;

    public SecFinancialMetricService(JdbcTemplate jdbc, SecFinancialMetricMappings mappings, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.mappings = mappings;
        this.objectMapper = objectMapper;
    }

    public int refresh(long companyId) {
        Map<ConceptKey, List<MetricDefinition>> configured = configuredConcepts();
        if (configured.isEmpty()) return 0;
        List<Object> args = new ArrayList<>();
        args.add(companyId);
        String pairs = configured.keySet().stream().map(key -> {
            args.add(key.taxonomy());
            args.add(key.concept());
            return "(x.taxonomy = ? AND x.concept = ?)";
        }).collect(Collectors.joining(" OR "));
        List<SourceFact> facts = jdbc.query("""
                SELECT x.source_record_id, x.taxonomy, x.concept, x.unit, x.observation_date, c.sec_cik,
                       x.period_start, x.reporting_period_end, x.fiscal_year, x.fiscal_period, x.form_type,
                       x.publication_date, x.value, x.currency, x.raw_payload,
                       COALESCE(f.accession_number, x.raw_payload->>'accn') AS accession_number,
                       f.filing_url, f.filed_at
                FROM sec_xbrl_facts x JOIN companies c ON c.id = x.company_id LEFT JOIN sec_filings f ON f.id = x.filing_id
                WHERE x.company_id = ? AND (""" + pairs + ")",
                (rs, row) -> new SourceFact(rs.getString("source_record_id"), rs.getString("taxonomy"),
                        rs.getString("concept"), rs.getString("unit"), localDate(rs.getDate("period_start")),
                        localDate(rs.getDate("reporting_period_end")), rs.getObject("fiscal_year", Integer.class),
                        rs.getString("fiscal_period"), rs.getString("form_type"),
                        firstDate(localDate(rs.getDate("publication_date")), localDate(rs.getDate("filed_at"))),
                        rs.getBigDecimal("value"), rs.getString("currency"), rs.getString("accession_number"),
                        filingUrl(rs.getString("filing_url"), rs.getString("accession_number"), rs.getString("sec_cik")),
                        context(rs.getString("raw_payload"))), args.toArray());

        List<MetricObservation> reported = normalize(facts, configured);
        List<MetricObservation> observations = new ArrayList<>(reported);
        List<MetricObservation> quarters = deriveStandaloneQuarters(reported);
        observations.addAll(quarters);
        observations.addAll(deriveFreeCashFlow(observations));
        observations.addAll(deriveEbitda(observations));
        observations.addAll(deriveTtm(observations));
        observations.addAll(deriveRatios(observations));
        int persisted = persist(companyId, observations);
        refreshLatestProjection(companyId);
        return persisted;
    }

    public boolean hasNormalizedMetrics(long companyId) {
        Boolean hasMetrics = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM normalized_financial_metrics WHERE company_id = ?)",
                Boolean.class, companyId);
        return Boolean.TRUE.equals(hasMetrics);
    }

    private Map<ConceptKey, List<MetricDefinition>> configuredConcepts() {
        Map<ConceptKey, List<MetricDefinition>> result = new LinkedHashMap<>();
        mappings.getConcepts().forEach((metricKey, configuredTags) -> {
            MetricDefinition definition = DEFINITIONS.get(metricKey);
            if (definition == null || configuredTags == null) return;
            for (String configuredTag : configuredTags.split(",")) {
                String[] parts = configuredTag.trim().split(":", 2);
                if (parts.length == 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
                    result.computeIfAbsent(new ConceptKey(parts[0].trim(), parts[1].trim()), ignored -> new ArrayList<>()).add(definition);
                }
            }
        });
        return result;
    }

    private List<MetricObservation> normalize(List<SourceFact> facts, Map<ConceptKey, List<MetricDefinition>> configured) {
        List<MetricObservation> result = new ArrayList<>();
        for (SourceFact fact : facts) {
            if (fact.end() == null || fact.value() == null || !financialForm(fact.form())) continue;
            for (MetricDefinition definition : configured.getOrDefault(new ConceptKey(fact.taxonomy(), fact.concept()), List.of())) {
                if (!validPeriod(fact, definition.periodKind()) || !validUnit(fact.unit(), definition.unitKind())) continue;
                String currency = fact.currency() == null ? currencyInUnit(fact.unit()) : fact.currency();
                String periodType = definition.periodKind() == PeriodKind.INSTANT ? "INSTANT" : durationType(fact.start(), fact.end());
                result.add(new MetricObservation(definition.statement(), definition.key(), definition.label(), fact.value(),
                        fact.unit(), currency, fact.start(), fact.end(), definition.periodKind().name(), periodType,
                        fact.fiscalYear(), fact.fiscalPeriod(), fact.form(), fact.filingDate(), fact.accession(),
                        fact.sourceUrl(), fact.taxonomy(), fact.concept(), fact.context(), List.of(fact.sourceRecordId()),
                        "RAW|" + fact.sourceRecordId() + "|" + definition.key(), null, false, REPORTED));
            }
        }
        flagConflictingMappings(result);
        return result;
    }

    private void flagConflictingMappings(List<MetricObservation> rows) {
        Map<String, List<Integer>> grouped = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            MetricObservation row = rows.get(i);
            String key = String.join("|", row.metric(), nullToEmpty(row.accession()), nullToEmpty(row.start()),
                    row.end().toString(), dimensionsContext(row.context()));
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(i);
        }
        grouped.values().forEach(indices -> {
            Set<BigDecimal> values = indices.stream().map(index -> rows.get(index).value().stripTrailingZeros()).collect(Collectors.toSet());
            if (values.size() > 1) for (int index : indices) rows.set(index, rows.get(index).withQuality(CONFLICT));
        });
    }

    private List<MetricObservation> deriveStandaloneQuarters(List<MetricObservation> reported) {
        List<MetricObservation> quarterCandidates = reported.stream()
                .filter(row -> row.periodType().equals("QUARTERLY") && usable(row)).collect(Collectors.toCollection(ArrayList::new));
        List<MetricObservation> cumulative = reported.stream()
                .filter(row -> row.periodType().equals("CUMULATIVE") && usable(row) && row.start() != null).toList();
        List<MetricObservation> annual = reported.stream()
                .filter(row -> row.periodType().equals("ANNUAL") && usable(row) && row.start() != null).toList();
        List<MetricObservation> derived = new ArrayList<>();
        for (MetricObservation current : cumulative) {
            MetricObservation prior = cumulative.stream().filter(candidate -> sameMetricPeriod(current, candidate) &&
                            candidate.start().equals(current.start()) && candidate.end().isBefore(current.end()) &&
                            sameFiscalYear(current, candidate) && candidate.end().isAfter(current.start().plusDays(40)))
                    .max(Comparator.comparing(MetricObservation::end).thenComparing(MetricObservation::filingDate,
                            Comparator.nullsFirst(Comparator.naturalOrder()))).orElseGet(() -> quarterCandidates.stream()
                            .filter(candidate -> sameMetricPeriod(current, candidate) && candidate.start().equals(current.start()) &&
                                    candidate.end().isBefore(current.end()) && sameFiscalYear(current, candidate))
                            .max(Comparator.comparing(MetricObservation::end).thenComparing(MetricObservation::filingDate,
                                    Comparator.nullsFirst(Comparator.naturalOrder()))).orElse(null));
            addQuarterDifference(current, prior, derived, quarterCandidates);
        }
        for (MetricObservation year : annual) {
            MetricObservation prior = cumulative.stream().filter(candidate -> sameMetricPeriod(year, candidate) &&
                            candidate.start().equals(year.start()) && candidate.end().isBefore(year.end()) &&
                            sameFiscalYear(year, candidate) && daysBetween(candidate.start(), candidate.end()) >= 210)
                    .max(Comparator.comparing(MetricObservation::end).thenComparing(MetricObservation::filingDate,
                            Comparator.nullsFirst(Comparator.naturalOrder()))).orElse(null);
            addQuarterDifference(year, prior, derived, quarterCandidates);
        }
        return derived;
    }

    private static void addQuarterDifference(MetricObservation current, MetricObservation prior,
            List<MetricObservation> derived, List<MetricObservation> existingQuarters) {
        if (prior == null || hasPeriod(existingQuarters, current.metric(), current.end(), current.currency())) return;
        long days = ChronoUnit.DAYS.between(prior.end(), current.end());
        if (days < 50 || days > 120 || current.value() == null || prior.value() == null) return;
        BigDecimal value = current.value().subtract(prior.value());
        derived.add(calculated(current, "QUARTERLY", prior.end().plusDays(1), current.end(), value,
                current.unit(), current.currency(), "Current cumulative value - previous cumulative value", List.of(current, prior)));
    }

    private List<MetricObservation> deriveFreeCashFlow(List<MetricObservation> rows) {
        List<MetricObservation> derived = new ArrayList<>();
        for (String type : List.of("QUARTERLY", "ANNUAL", "TTM")) {
            Map<LocalDate, MetricObservation> operatingCash = latestByEnd(rows, "cashflow.operating_cash_flow", type);
            Map<LocalDate, MetricObservation> capex = latestByEnd(rows, "cashflow.capital_expenditures", type);
            operatingCash.forEach((end, operating) -> {
                MetricObservation spending = capex.get(end);
                if (spending != null && sameCurrency(operating, spending)) {
                    derived.add(calculated(operating, type, operating.start(), end,
                            operating.value().subtract(spending.value().abs()), operating.unit(), operating.currency(),
                            "Operating cash flow - absolute capital expenditures", List.of(operating, spending),
                            "cashflow.free_cash_flow", "Free cash flow"));
                }
            });
        }
        return derived;
    }

    private List<MetricObservation> deriveEbitda(List<MetricObservation> rows) {
        List<MetricObservation> derived = new ArrayList<>();
        for (String type : List.of("QUARTERLY", "ANNUAL", "TTM")) {
            Map<LocalDate, MetricObservation> operating = latestByEnd(rows, "income.operating_income", type);
            Map<LocalDate, MetricObservation> da = latestByEnd(rows, "income.depreciation_and_amortization", type);
            operating.forEach((end, income) -> {
                MetricObservation depreciation = da.get(end);
                if (depreciation != null && sameCurrency(income, depreciation)) {
                    derived.add(calculated(income, type, income.start(), end, income.value().add(depreciation.value().abs()),
                            income.unit(), income.currency(), "Operating income + depreciation and amortization", List.of(income, depreciation),
                            "income.ebitda", "EBITDA"));
                }
            });
        }
        return derived;
    }

    private List<MetricObservation> deriveTtm(List<MetricObservation> rows) {
        Map<String, List<MetricObservation>> byMetric = rows.stream().filter(row -> row.periodType().equals("QUARTERLY") && usable(row))
                .filter(row -> !row.metric().equals("income.basic_weighted_average_shares") &&
                        !row.metric().equals("income.diluted_weighted_average_shares"))
                .collect(Collectors.groupingBy(row -> row.metric() + "|" + nullToEmpty(row.currency())));
        List<MetricObservation> result = new ArrayList<>();
        byMetric.forEach((metric, candidates) -> {
            List<MetricObservation> periods = latestPeriods(candidates);
            for (int endIndex = 3; endIndex < periods.size(); endIndex++) {
                List<MetricObservation> window = periods.subList(endIndex - 3, endIndex + 1);
                long span = ChronoUnit.DAYS.between(window.getFirst().start(), window.getLast().end());
                if (span < 330 || span > 380 || window.stream().anyMatch(row -> !sameCurrency(window.getFirst(), row))) continue;
                BigDecimal total = window.stream().map(MetricObservation::value).reduce(BigDecimal.ZERO, BigDecimal::add);
                result.add(calculated(window.getLast(), "TTM", window.getFirst().start(), window.getLast().end(), total,
                        window.getFirst().unit(), window.getFirst().currency(), "Sum of the latest four standalone quarters", window));
            }
        });
        return result;
    }

    private List<MetricObservation> deriveRatios(List<MetricObservation> rows) {
        List<MetricObservation> result = new ArrayList<>();
        for (String type : List.of("QUARTERLY", "ANNUAL", "TTM")) {
            Map<String, Map<LocalDate, MetricObservation>> metrics = new HashMap<>();
            rows.stream().filter(row -> row.periodType().equals(type) && usable(row)).forEach(row ->
                    metrics.computeIfAbsent(row.metric(), ignored -> latestByEnd(rows, row.metric(), type)));
            Map<LocalDate, MetricObservation> revenue = metrics.getOrDefault("income.revenue", Map.of());
            revenue.forEach((end, currentRevenue) -> {
                Map<LocalDate, MetricObservation> priorRevenue = metrics.get("income.revenue");
                MetricObservation comparable = previousPeriod(priorRevenue, end, type.equals("QUARTERLY") || type.equals("TTM"));
                if (comparable != null && comparable.value().signum() != 0) addRatio(result, currentRevenue, type, "ratios.revenue_yoy_growth", "Revenue growth", currentRevenue.value().subtract(comparable.value()).divide(comparable.value().abs(), 12, java.math.RoundingMode.HALF_UP), "(current revenue - prior-year revenue) / absolute prior-year revenue", List.of(currentRevenue, comparable));
                if (type.equals("QUARTERLY")) {
                    MetricObservation priorQuarter = priorRevenue.entrySet().stream().filter(entry -> entry.getKey().isBefore(end))
                            .filter(entry -> ChronoUnit.DAYS.between(entry.getKey(), end) >= 50 && ChronoUnit.DAYS.between(entry.getKey(), end) <= 120)
                            .max(Map.Entry.comparingByKey()).map(Map.Entry::getValue).orElse(null);
                    if (priorQuarter != null && priorQuarter.value().signum() != 0) addRatio(result, currentRevenue, type,
                            "ratios.revenue_qoq_growth", "Revenue quarter-over-quarter growth",
                            currentRevenue.value().subtract(priorQuarter.value()).divide(priorQuarter.value().abs(), 12, java.math.RoundingMode.HALF_UP),
                            "(current-quarter revenue - prior-quarter revenue) / absolute prior-quarter revenue", List.of(currentRevenue, priorQuarter));
                }
                addMargin(result, metrics, currentRevenue, end, type, "income.gross_profit", "ratios.gross_margin", "Gross margin");
                addMargin(result, metrics, currentRevenue, end, type, "income.operating_income", "ratios.operating_margin", "Operating margin");
                addMargin(result, metrics, currentRevenue, end, type, "income.ebitda", "ratios.ebitda_margin", "EBITDA margin");
                addMargin(result, metrics, currentRevenue, end, type, "income.net_income", "ratios.net_profit_margin", "Net profit margin");
                addMargin(result, metrics, currentRevenue, end, type, "cashflow.stock_based_compensation", "ratios.stock_based_compensation_to_revenue", "Stock-based compensation / revenue");
                addMargin(result, metrics, currentRevenue, end, type, "cashflow.free_cash_flow", "ratios.free_cash_flow_margin", "Free cash flow margin");
                addMargin(result, metrics, currentRevenue, end, type, "cashflow.capital_expenditures", "ratios.capital_expenditures_to_revenue", "Capital expenditures / revenue");
            });
            Map<LocalDate, MetricObservation> operatingIncome = metrics.getOrDefault("income.operating_income", Map.of());
            Map<LocalDate, MetricObservation> interest = metrics.getOrDefault("income.interest_expense", Map.of());
            operatingIncome.forEach((end, operating) -> {
                MetricObservation interestExpense = interest.get(end);
                if (interestExpense != null && interestExpense.value().signum() != 0 && sameCurrency(operating, interestExpense)) {
                    addRatio(result, operating, type, "ratios.interest_coverage", "Interest coverage",
                            operating.value().divide(interestExpense.value().abs(), 12, java.math.RoundingMode.HALF_UP),
                            "Operating income / absolute interest expense", List.of(operating, interestExpense));
                }
            });
            if (type.equals("QUARTERLY")) deriveBalanceRatios(rows, result);
            deriveReturnRatios(rows, result, metrics, type);
            deriveDilutedShareGrowth(result, metrics, type);
        }
        return result;
    }

    private void deriveBalanceRatios(List<MetricObservation> rows, List<MetricObservation> result) {
        Map<String, Map<LocalDate, MetricObservation>> instant = new HashMap<>();
        for (String key : List.of("balance.total_current_assets", "balance.current_liabilities", "balance.cash_and_cash_equivalents",
                "balance.short_term_investments", "balance.accounts_receivable", "balance.current_debt",
                "balance.long_term_debt", "balance.stockholders_equity")) {
            instant.put(key, latestByEnd(rows, key, "INSTANT"));
        }
        Set<LocalDate> ends = instant.values().stream().flatMap(map -> map.keySet().stream()).collect(Collectors.toSet());
        for (LocalDate end : ends) {
            MetricObservation currentAssets = valueAt(instant, "balance.total_current_assets", end);
            MetricObservation currentLiabilities = valueAt(instant, "balance.current_liabilities", end);
            if (currentAssets != null && currentLiabilities != null && currentLiabilities.value().signum() != 0 && sameCurrency(currentAssets, currentLiabilities)) {
                addRatio(result, currentAssets, "INSTANT", "ratios.current_ratio", "Current ratio",
                        currentAssets.value().divide(currentLiabilities.value(), 12, java.math.RoundingMode.HALF_UP),
                        "Total current assets / current liabilities", List.of(currentAssets, currentLiabilities));
            }
            MetricObservation cash = valueAt(instant, "balance.cash_and_cash_equivalents", end);
            MetricObservation shortInvestments = valueAt(instant, "balance.short_term_investments", end);
            MetricObservation receivables = valueAt(instant, "balance.accounts_receivable", end);
            if (cash != null && shortInvestments != null && receivables != null && currentLiabilities != null &&
                    currentLiabilities.value().signum() != 0 && sameCurrency(cash, shortInvestments) && sameCurrency(cash, receivables) && sameCurrency(cash, currentLiabilities)) {
                addRatio(result, cash, "INSTANT", "ratios.quick_ratio", "Quick ratio",
                        cash.value().add(shortInvestments.value()).add(receivables.value()).divide(currentLiabilities.value(), 12, java.math.RoundingMode.HALF_UP),
                        "(Cash + short-term investments + accounts receivable) / current liabilities", List.of(cash, shortInvestments, receivables, currentLiabilities));
            }
            MetricObservation currentDebt = valueAt(instant, "balance.current_debt", end);
            MetricObservation longDebt = valueAt(instant, "balance.long_term_debt", end);
            MetricObservation equity = valueAt(instant, "balance.stockholders_equity", end);
            if (currentDebt != null && longDebt != null && sameCurrency(currentDebt, longDebt)) {
                BigDecimal debt = currentDebt.value().add(longDebt.value());
                result.add(calculated(currentDebt, "INSTANT", null, end, debt, currentDebt.unit(), currentDebt.currency(),
                        "Current debt + long-term debt", List.of(currentDebt, longDebt), "balance.total_debt", "Total debt"));
                if (equity != null && equity.value().signum() != 0 && sameCurrency(currentDebt, equity)) {
                    addRatio(result, equity, "INSTANT", "ratios.debt_to_equity", "Debt-to-equity",
                            debt.divide(equity.value(), 12, java.math.RoundingMode.HALF_UP),
                            "(Current debt + long-term debt) / stockholders' equity", List.of(currentDebt, longDebt, equity));
                }
                if (cash != null && shortInvestments != null && sameCurrency(currentDebt, cash) && sameCurrency(currentDebt, shortInvestments)) {
                    BigDecimal netDebt = debt.subtract(cash.value()).subtract(shortInvestments.value());
                    addRatio(result, currentDebt, "INSTANT", "ratios.net_debt", "Net debt", netDebt,
                            "Current debt + long-term debt - cash - short-term investments", List.of(currentDebt, longDebt, cash, shortInvestments), currentDebt.unit());
                    MetricObservation ebitda = latestByEnd(rows, "income.ebitda", "TTM").get(end);
                    if (ebitda != null && ebitda.value().signum() > 0 && sameCurrency(currentDebt, ebitda)) {
                        addRatio(result, ebitda, "INSTANT", "ratios.net_debt_to_ebitda", "Net debt / EBITDA",
                                netDebt.divide(ebitda.value(), 12, java.math.RoundingMode.HALF_UP),
                                "Net debt / TTM EBITDA", List.of(currentDebt, longDebt, cash, shortInvestments, ebitda));
                    }
                }
            }
        }
    }

    private void deriveReturnRatios(List<MetricObservation> rows, List<MetricObservation> result,
            Map<String, Map<LocalDate, MetricObservation>> metrics, String type) {
        Map<LocalDate, MetricObservation> equity = latestByEnd(rows, "balance.stockholders_equity", "INSTANT");
        Map<LocalDate, MetricObservation> assets = latestByEnd(rows, "balance.total_assets", "INSTANT");
        Map<LocalDate, MetricObservation> debtCurrent = latestByEnd(rows, "balance.current_debt", "INSTANT");
        Map<LocalDate, MetricObservation> debtLong = latestByEnd(rows, "balance.long_term_debt", "INSTANT");
        Map<LocalDate, MetricObservation> cash = latestByEnd(rows, "balance.cash_and_cash_equivalents", "INSTANT");
        Map<LocalDate, MetricObservation> income = metrics.getOrDefault("income.net_income", Map.of());
        Map<LocalDate, MetricObservation> operating = metrics.getOrDefault("income.operating_income", Map.of());
        Map<LocalDate, MetricObservation> pretax = metrics.getOrDefault("income.income_before_taxes", Map.of());
        Map<LocalDate, MetricObservation> tax = metrics.getOrDefault("income.income_tax_expense", Map.of());
        income.forEach((end, netIncome) -> {
            LocalDate previousEnd = previousInstantDate(equity.keySet(), end, type);
            MetricObservation currentEquity = equity.get(end);
            MetricObservation previousEquity = previousEnd == null ? null : equity.get(previousEnd);
            if (currentEquity != null && previousEquity != null && sameCurrency(currentEquity, previousEquity)) {
                BigDecimal averageEquity = currentEquity.value().add(previousEquity.value()).divide(BigDecimal.valueOf(2), 12, java.math.RoundingMode.HALF_UP);
                if (averageEquity.signum() != 0 && sameCurrency(netIncome, currentEquity)) {
                    addRatio(result, netIncome, type, "ratios.return_on_equity", "Return on equity",
                            netIncome.value().divide(averageEquity, 12, java.math.RoundingMode.HALF_UP),
                            "Net income / average beginning and ending stockholders' equity", List.of(netIncome, currentEquity, previousEquity));
                }
            }
            LocalDate priorAssetsDate = previousInstantDate(assets.keySet(), end, type);
            MetricObservation currentAssets = assets.get(end);
            MetricObservation priorAssets = priorAssetsDate == null ? null : assets.get(priorAssetsDate);
            if (currentAssets != null && priorAssets != null && sameCurrency(currentAssets, priorAssets) &&
                    sameCurrency(netIncome, currentAssets)) {
                BigDecimal averageAssets = currentAssets.value().add(priorAssets.value())
                        .divide(BigDecimal.valueOf(2), 12, java.math.RoundingMode.HALF_UP);
                if (averageAssets.signum() != 0) addRatio(result, netIncome, type, "ratios.return_on_assets", "Return on assets",
                        netIncome.value().divide(averageAssets, 12, java.math.RoundingMode.HALF_UP),
                        "Net income / average beginning and ending total assets", List.of(netIncome, currentAssets, priorAssets));
            }
            MetricObservation opIncome = operating.get(end);
            MetricObservation beforeTax = pretax.get(end);
            MetricObservation taxExpense = tax.get(end);
            MetricObservation shortDebt = debtCurrent.get(end);
            MetricObservation longDebt = debtLong.get(end);
            MetricObservation cashValue = cash.get(end);
            MetricObservation priorEquity = previousEnd == null ? null : equity.get(previousEnd);
            if (opIncome == null || beforeTax == null || taxExpense == null || shortDebt == null || longDebt == null ||
                    cashValue == null || currentEquity == null || priorEquity == null || beforeTax.value().signum() <= 0 ||
                    taxExpense.value().signum() < 0 || taxExpense.value().compareTo(beforeTax.value()) > 0 ||
                    !sameCurrency(opIncome, beforeTax) || !sameCurrency(opIncome, taxExpense) ||
                    !sameCurrency(opIncome, shortDebt) || !sameCurrency(opIncome, longDebt) ||
                    !sameCurrency(opIncome, currentEquity) || !sameCurrency(opIncome, cashValue) ||
                    !sameCurrency(opIncome, priorEquity)) return;
            BigDecimal afterTaxOperatingIncome = opIncome.value().multiply(BigDecimal.ONE.subtract(taxExpense.value().divide(beforeTax.value(), 12, java.math.RoundingMode.HALF_UP)));
            BigDecimal capitalNow = shortDebt.value().add(longDebt.value()).add(currentEquity.value()).subtract(cashValue.value());
            LocalDate previousCashDate = previousInstantDate(cash.keySet(), end, type);
            if (previousCashDate == null || !previousCashDate.equals(previousEnd)) return;
            MetricObservation priorDebtCurrent = previousCashDate == null ? null : debtCurrent.get(previousCashDate);
            MetricObservation priorDebtLong = previousCashDate == null ? null : debtLong.get(previousCashDate);
            MetricObservation priorCash = previousCashDate == null ? null : cash.get(previousCashDate);
            if (priorDebtCurrent == null || priorDebtLong == null || priorCash == null ||
                    !sameCurrency(opIncome, priorDebtCurrent) || !sameCurrency(opIncome, priorDebtLong) ||
                    !sameCurrency(opIncome, priorCash)) return;
            BigDecimal capitalPrior = priorDebtCurrent.value().add(priorDebtLong.value()).add(priorEquity.value()).subtract(priorCash.value());
            BigDecimal averageCapital = capitalNow.add(capitalPrior).divide(BigDecimal.valueOf(2), 12, java.math.RoundingMode.HALF_UP);
            if (averageCapital.signum() == 0) return;
            addRatio(result, opIncome, type, "ratios.return_on_invested_capital", "Return on invested capital",
                    afterTaxOperatingIncome.divide(averageCapital, 12, java.math.RoundingMode.HALF_UP),
                    "NOPAT / average invested capital; NOPAT = operating income × (1 - income tax expense / pretax income); invested capital = debt + equity - cash",
                    List.of(opIncome, beforeTax, taxExpense, shortDebt, longDebt, currentEquity, cashValue, priorDebtCurrent, priorDebtLong, priorEquity, priorCash));
        });
    }

    private void deriveDilutedShareGrowth(List<MetricObservation> result,
            Map<String, Map<LocalDate, MetricObservation>> metrics, String type) {
        if (type.equals("INSTANT")) return;
        Map<LocalDate, MetricObservation> shares = metrics.getOrDefault("income.diluted_weighted_average_shares", Map.of());
        shares.forEach((end, current) -> {
            MetricObservation prior = previousPeriod(shares, end, true);
            if (prior != null && prior.value().signum() != 0) {
                addRatio(result, current, type, "ratios.diluted_share_growth", "Diluted share growth",
                        current.value().subtract(prior.value()).divide(prior.value().abs(), 12, java.math.RoundingMode.HALF_UP),
                        "(current diluted weighted average shares - prior-year diluted weighted average shares) / absolute prior-year shares", List.of(current, prior));
            }
        });
    }

    private void addMargin(List<MetricObservation> result, Map<String, Map<LocalDate, MetricObservation>> metrics,
            MetricObservation denominator, LocalDate end, String type, String numeratorKey, String resultKey, String label) {
        MetricObservation numerator = metrics.getOrDefault(numeratorKey, Map.of()).get(end);
        if (numerator != null && denominator.value().signum() != 0 && sameCurrency(numerator, denominator)) {
            addRatio(result, denominator, type, resultKey, label,
                    numerator.value().divide(denominator.value(), 12, java.math.RoundingMode.HALF_UP),
                    numerator.label() + " / revenue", List.of(numerator, denominator));
        }
    }

    private static MetricObservation previousPeriod(Map<LocalDate, MetricObservation> periods, LocalDate end, boolean yearEarlier) {
        if (periods == null) return null;
        return periods.entrySet().stream().filter(entry -> entry.getKey().isBefore(end))
                .filter(entry -> !yearEarlier || ChronoUnit.DAYS.between(entry.getKey(), end) >= 330 && ChronoUnit.DAYS.between(entry.getKey(), end) <= 400)
                .max(Map.Entry.comparingByKey()).map(Map.Entry::getValue).orElse(null);
    }

    private static LocalDate previousInstantDate(Set<LocalDate> dates, LocalDate end, String type) {
        long minimumDays = type.equals("ANNUAL") || type.equals("TTM") ? 330 : 50;
        long maximumDays = type.equals("ANNUAL") || type.equals("TTM") ? 400 : 120;
        return dates.stream().filter(date -> date.isBefore(end))
                .filter(date -> ChronoUnit.DAYS.between(date, end) >= minimumDays && ChronoUnit.DAYS.between(date, end) <= maximumDays)
                .max(LocalDate::compareTo).orElse(null);
    }

    private static MetricObservation valueAt(Map<String, Map<LocalDate, MetricObservation>> metrics, String key, LocalDate end) {
        return metrics.getOrDefault(key, Map.of()).get(end);
    }

    private static void addRatio(List<MetricObservation> target, MetricObservation reference, String periodType,
            String key, String label, BigDecimal value, String formula, List<MetricObservation> sources) {
        addRatio(target, reference, periodType, key, label, value, formula, sources, "ratio");
    }

    private static void addRatio(List<MetricObservation> target, MetricObservation reference, String periodType,
            String key, String label, BigDecimal value, String formula, List<MetricObservation> sources, String unit) {
        target.add(calculated(reference, periodType, reference.start(), reference.end(), value, unit,
                unit.equals("ratio") ? null : reference.currency(), formula,
                sources, key, label));
    }

    private static MetricObservation calculated(MetricObservation reference, String periodType, LocalDate start,
            LocalDate end, BigDecimal value, String unit, String currency, String formula, List<MetricObservation> sources) {
        return calculated(reference, periodType, start, end, value, unit, currency, formula, sources,
                reference.metric(), reference.label());
    }

    private static MetricObservation calculated(MetricObservation reference, String periodType, LocalDate start,
            LocalDate end, BigDecimal value, String unit, String currency, String formula, List<MetricObservation> sources,
            String metric, String label) {
        List<String> refs = sources.stream().flatMap(source -> source.sourceRefs().stream()).distinct().sorted().toList();
        MetricObservation latest = sources.stream().max(Comparator.comparing(MetricObservation::filingDate,
                Comparator.nullsFirst(Comparator.naturalOrder()))).orElse(reference);
        String key = "CALC|" + metric + "|" + periodType + "|" + start + "|" + end + "|" + hash(String.join("|", refs));
        String fiscalPeriod = periodType.equals("TTM") ? "TTM" :
                periodType.equals("QUARTERLY") && reference.periodType().equals("ANNUAL") ? "Q4" : reference.fiscalPeriod();
        return new MetricObservation(metric.substring(0, metric.indexOf('.')), metric, label, value, unit, currency,
                start, end, periodType.equals("INSTANT") ? "INSTANT" : "DURATION", periodType,
                reference.fiscalYear(), fiscalPeriod, latest.form(), latest.filingDate(), latest.accession(),
                latest.sourceUrl(), latest.taxonomy(), latest.concept(), latest.context(), refs, key, formula, true, "CALCULATED");
    }

    private static Map<LocalDate, MetricObservation> latestByEnd(List<MetricObservation> rows, String metric, String type) {
        Map<LocalDate, List<MetricObservation>> byEnd = rows.stream()
                .filter(row -> row.metric().equals(metric) && row.periodType().equals(type) && usable(row))
                .collect(Collectors.groupingBy(MetricObservation::end));
        Map<LocalDate, MetricObservation> result = new HashMap<>();
        byEnd.forEach((end, candidates) -> {
            if (candidates.stream().map(row -> nullToEmpty(row.currency())).distinct().count() == 1) {
                candidates.stream().max(Comparator.comparing(MetricObservation::filingDate,
                        Comparator.nullsFirst(Comparator.naturalOrder()))).ifPresent(row -> result.put(end, row));
            }
        });
        return result;
    }

    private static List<MetricObservation> latestPeriods(List<MetricObservation> rows) {
        Map<String, List<MetricObservation>> byPeriod = rows.stream().collect(Collectors.groupingBy(row ->
                row.metric() + "|" + row.periodType() + "|" + row.end() + "|" + nullToEmpty(row.currency())));
        List<MetricObservation> result = new ArrayList<>();
        byPeriod.values().forEach(period -> period.stream().filter(SecFinancialMetricService::usable)
                .max(Comparator.comparing(MetricObservation::filingDate, Comparator.nullsFirst(Comparator.naturalOrder())))
                .ifPresent(result::add));
        result.sort(Comparator.comparing(MetricObservation::end));
        return result;
    }

    private static boolean hasPeriod(List<MetricObservation> rows, String metric, LocalDate end, String currency) {
        return rows.stream().anyMatch(row -> row.metric().equals(metric) && row.end().equals(end) && java.util.Objects.equals(row.currency(), currency));
    }

    private static boolean sameMetricPeriod(MetricObservation left, MetricObservation right) {
        return left.metric().equals(right.metric()) && java.util.Objects.equals(left.currency(), right.currency()) &&
                java.util.Objects.equals(left.unit(), right.unit());
    }

    private static boolean sameFiscalYear(MetricObservation left, MetricObservation right) {
        return left.fiscalYear() == null || right.fiscalYear() == null || left.fiscalYear().equals(right.fiscalYear());
    }

    private static boolean sameCurrency(MetricObservation left, MetricObservation right) {
        return java.util.Objects.equals(left.currency(), right.currency());
    }

    private static boolean usable(MetricObservation row) {
        return !CONFLICT.equals(row.quality()) && row.value() != null;
    }

    private static boolean validPeriod(SourceFact fact, PeriodKind expected) {
        return expected == PeriodKind.INSTANT ? fact.start() == null : fact.start() != null && fact.start().isBefore(fact.end());
    }

    private static boolean validUnit(String unit, UnitKind kind) {
        if (unit == null || unit.isBlank()) return false;
        String normalized = unit.replace(" ", "").toLowerCase(Locale.ROOT);
        return switch (kind) {
            case SHARES -> normalized.equals("shares") || normalized.equals("share");
            case PER_SHARE -> normalized.matches("[a-z]{3}(/shares|-per-shares)") && validCurrency(normalized.substring(0, 3));
            case CURRENCY -> !normalized.contains("/") && !normalized.contains("-per-") && validCurrency(normalized);
        };
    }

    private static boolean validCurrency(String currency) {
        if (currency == null || currency.isBlank()) return false;
        try { java.util.Currency.getInstance(currency.toUpperCase(Locale.ROOT)); return true; }
        catch (IllegalArgumentException ignored) { return false; }
    }

    private static String currencyInUnit(String unit) {
        String normalized = unit == null ? "" : unit.replace(" ", "");
        int slash = normalized.indexOf('/');
        int per = normalized.indexOf("-per-");
        int separator = slash < 0 ? per : per < 0 ? slash : Math.min(slash, per);
        String candidate = separator < 0 ? normalized : normalized.substring(0, separator);
        try { return java.util.Currency.getInstance(candidate.toUpperCase(Locale.ROOT)).getCurrencyCode(); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static String durationType(LocalDate start, LocalDate end) {
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        if (days >= 50 && days <= 120) return "QUARTERLY";
        if (days >= 330 && days <= 380) return "ANNUAL";
        return "CUMULATIVE";
    }

    private static boolean financialForm(String form) {
        return java.util.Set.of("10-K", "10-K/A", "10-Q", "10-Q/A", "8-K", "8-K/A",
                "20-F", "20-F/A", "40-F", "40-F/A", "6-K", "6-K/A").contains(form);
    }

    private int persist(long companyId, List<MetricObservation> rows) {
        List<Object[]> batch = rows.stream().map(row -> new Object[]{companyId, row.metric().substring(0, row.metric().indexOf('.')),
                row.metric(), row.label(), row.value(), row.unit(), row.currency(), sqlDate(row.start()), sqlDate(row.end()),
                row.periodKind(), row.periodType(), row.fiscalYear(), row.fiscalPeriod(), row.form(), sqlDate(row.filingDate()),
                row.accession(), row.sourceUrl(), row.taxonomy(), row.concept(), row.context(), json(row.sourceRefs()), row.sourceKey(),
                row.formula(), row.calculated(), row.quality()}).toList();
        int inserted = 0;
        for (int from = 0; from < batch.size(); from += 500) {
            List<Object[]> portion = batch.subList(from, Math.min(from + 500, batch.size()));
            int[] counts = jdbc.batchUpdate("""
                    INSERT INTO normalized_financial_metrics(company_id, statement_name, canonical_metric, metric_label, value,
                        unit, currency, period_start, period_end, period_kind, period_type, fiscal_year, fiscal_period,
                        form_type, filing_date, accession_number, source_url, taxonomy, concept, context_dimensions,
                        source_fact_refs, source_key, calculation_formula, is_calculated, quality_status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, ?, ?, ?)
                    ON CONFLICT(source_key) DO UPDATE SET metric_label = EXCLUDED.metric_label, value = EXCLUDED.value,
                        unit = EXCLUDED.unit, currency = EXCLUDED.currency, quality_status = EXCLUDED.quality_status,
                        context_dimensions = EXCLUDED.context_dimensions, source_fact_refs = EXCLUDED.source_fact_refs,
                        calculation_formula = EXCLUDED.calculation_formula, calculation_version = EXCLUDED.calculation_version
                    """, portion);
            for (int count : counts) if (count > 0) inserted += count;
        }
        return inserted;
    }

    private void refreshLatestProjection(long companyId) {
        jdbc.update("""
                WITH period_versions AS (
                    SELECT m.*, ROW_NUMBER() OVER (PARTITION BY company_id, canonical_metric, period_type,
                        period_start, period_end, context_dimensions->'dimensions'
                        ORDER BY filing_date DESC NULLS LAST, retrieved_at DESC, id DESC) AS version_rank
                    FROM normalized_financial_metrics m
                    WHERE company_id = ? AND value IS NOT NULL
                      AND (context_dimensions->'dimensions' IS NULL OR context_dimensions->'dimensions' = '[]'::jsonb)
                      AND ((period_kind = 'INSTANT' AND period_type = 'INSTANT')
                        OR (canonical_metric IN ('ratios.revenue_qoq_growth', 'ratios.diluted_share_growth',
                            'income.basic_weighted_average_shares', 'income.diluted_weighted_average_shares')
                            AND period_type = 'QUARTERLY')
                        OR (period_kind = 'DURATION' AND period_type = 'TTM'))
                ), ranked AS (
                    SELECT period_versions.*, ROW_NUMBER() OVER (PARTITION BY canonical_metric ORDER BY
                        period_end DESC, filing_date DESC NULLS LAST, retrieved_at DESC) AS metric_rank
                    FROM period_versions
                    WHERE version_rank = 1 AND quality_status <> 'CONFLICTING_MAPPING'
                )
                INSERT INTO company_metric_latest(company_id, canonical_metric, statement_name, metric_label, value, unit,
                    currency, period_start, period_end, period_kind, period_type, fiscal_year, fiscal_period, form_type,
                    filing_date, accession_number, source_url, taxonomy, concept, context_dimensions, source_fact_refs,
                    calculation_formula, calculation_version, is_calculated, quality_status, retrieved_at)
                SELECT company_id, canonical_metric, statement_name, metric_label, value, unit, currency, period_start,
                    period_end, period_kind, period_type, fiscal_year, fiscal_period, form_type, filing_date,
                    accession_number, source_url, taxonomy, concept, context_dimensions, source_fact_refs,
                    calculation_formula, calculation_version, is_calculated, quality_status, now()
                FROM ranked WHERE metric_rank = 1
                ON CONFLICT(company_id, canonical_metric) DO UPDATE SET statement_name = EXCLUDED.statement_name,
                    metric_label = EXCLUDED.metric_label, value = EXCLUDED.value, unit = EXCLUDED.unit,
                    currency = EXCLUDED.currency, period_start = EXCLUDED.period_start, period_end = EXCLUDED.period_end,
                    period_kind = EXCLUDED.period_kind, period_type = EXCLUDED.period_type, fiscal_year = EXCLUDED.fiscal_year,
                    fiscal_period = EXCLUDED.fiscal_period, form_type = EXCLUDED.form_type, filing_date = EXCLUDED.filing_date,
                    accession_number = EXCLUDED.accession_number, source_url = EXCLUDED.source_url, taxonomy = EXCLUDED.taxonomy,
                    concept = EXCLUDED.concept, context_dimensions = EXCLUDED.context_dimensions,
                    source_fact_refs = EXCLUDED.source_fact_refs, calculation_formula = EXCLUDED.calculation_formula,
                    calculation_version = EXCLUDED.calculation_version, is_calculated = EXCLUDED.is_calculated,
                    quality_status = EXCLUDED.quality_status, retrieved_at = EXCLUDED.retrieved_at
                """, companyId);
        jdbc.update("""
                DELETE FROM company_metric_latest latest WHERE company_id = ? AND NOT EXISTS (
                    SELECT 1 FROM normalized_financial_metrics source
                    WHERE source.company_id = latest.company_id AND source.canonical_metric = latest.canonical_metric
                      AND source.value IS NOT NULL AND source.quality_status <> 'CONFLICTING_MAPPING'
                      AND (source.context_dimensions->'dimensions' IS NULL OR source.context_dimensions->'dimensions' = '[]'::jsonb)
                      AND ((source.period_kind = 'INSTANT' AND source.period_type = 'INSTANT')
                        OR (source.canonical_metric IN ('ratios.revenue_qoq_growth', 'ratios.diluted_share_growth',
                            'income.basic_weighted_average_shares', 'income.diluted_weighted_average_shares')
                            AND source.period_type = 'QUARTERLY')
                        OR (source.period_kind = 'DURATION' AND source.period_type = 'TTM')))
                """, companyId);
    }

    private String context(String rawPayload) {
        try {
            JsonNode raw = objectMapper.readTree(rawPayload);
            ObjectNode context = objectMapper.createObjectNode();
            if (raw.has("frame")) context.set("frame", raw.get("frame"));
            if (raw.has("dimensions")) context.set("dimensions", raw.get("dimensions"));
            return context.toString();
        } catch (Exception ignored) {
            return "{}";
        }
    }

    private String dimensionsContext(String context) {
        try {
            JsonNode dimensions = objectMapper.readTree(context).path("dimensions");
            return dimensions.isMissingNode() ? "" : dimensions.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String json(List<String> strings) {
        return strings.stream().map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest, 0, 12);
        } catch (java.security.NoSuchAlgorithmException ignored) {
            return Integer.toHexString(text.hashCode());
        }
    }

    private static long daysBetween(LocalDate start, LocalDate end) { return ChronoUnit.DAYS.between(start, end) + 1; }
    private static LocalDate localDate(Date value) { return value == null ? null : value.toLocalDate(); }
    private static Date sqlDate(LocalDate value) { return value == null ? null : Date.valueOf(value); }
    private static LocalDate firstDate(LocalDate first, LocalDate second) { return first == null ? second : first; }
    private static String nullToEmpty(Object value) { return value == null ? "" : value.toString(); }
    private static String filingUrl(String existing, String accession, String cik) {
        if (existing != null && !existing.isBlank()) return existing;
        if (accession == null || accession.isBlank() || cik == null || cik.isBlank()) return null;
        return "https://www.sec.gov/Archives/edgar/data/" + cik.replaceFirst("^0+(?!$)", "") + "/" + accession.replace("-", "") + "/";
    }

    private static Map<String, MetricDefinition> definitions() {
        Map<String, MetricDefinition> result = new LinkedHashMap<>();
        add(result, "income", PeriodKind.DURATION, UnitKind.CURRENCY,
                "revenue:Revenue", "cost_of_revenue:Cost of revenue", "gross_profit:Gross profit",
                "research_and_development:Research and development", "selling_general_and_administrative:Selling, general and administrative",
                "depreciation_and_amortization:Depreciation and amortization", "operating_expenses:Operating expenses",
                "operating_income:Operating income", "interest_income:Interest income", "interest_expense:Interest expense",
                "income_before_taxes:Income before taxes", "income_tax_expense:Income tax expense", "net_income:Net income");
        add(result, "income", PeriodKind.DURATION, UnitKind.PER_SHARE,
                "basic_eps:Basic earnings per share", "diluted_eps:Diluted earnings per share");
        add(result, "income", PeriodKind.DURATION, UnitKind.SHARES,
                "basic_weighted_average_shares:Basic weighted average shares", "diluted_weighted_average_shares:Diluted weighted average shares");
        add(result, "balance", PeriodKind.INSTANT, UnitKind.CURRENCY,
                "cash_and_cash_equivalents:Cash and cash equivalents", "short_term_investments:Short-term investments",
                "accounts_receivable:Accounts receivable", "inventory:Inventory", "other_current_assets:Other current assets",
                "total_current_assets:Total current assets", "property_plant_and_equipment:Property, plant and equipment",
                "goodwill:Goodwill", "intangible_assets:Intangible assets", "total_assets:Total assets",
                "accounts_payable:Accounts payable", "current_debt:Current debt", "current_liabilities:Current liabilities",
                "long_term_debt:Long-term debt", "total_liabilities:Total liabilities", "stockholders_equity:Stockholders' equity",
                "retained_earnings:Retained earnings");
        add(result, "balance", PeriodKind.INSTANT, UnitKind.SHARES, "shares_outstanding:Shares outstanding");
        add(result, "cashflow", PeriodKind.DURATION, UnitKind.CURRENCY,
                "net_income:Net income", "depreciation_and_amortization:Depreciation and amortization",
                "stock_based_compensation:Stock-based compensation", "changes_in_working_capital:Changes in working capital",
                "operating_cash_flow:Operating cash flow", "capital_expenditures:Capital expenditures", "acquisitions:Acquisitions",
                "investments:Investments", "debt_issuance:Debt issuance", "debt_repayment:Debt repayment",
                "share_repurchases:Share repurchases", "dividends_paid:Dividends paid", "financing_cash_flow:Financing cash flow",
                "investing_cash_flow:Investing cash flow", "net_change_in_cash:Net change in cash", "free_cash_flow:Free cash flow");
        return Map.copyOf(result);
    }

    private static void add(Map<String, MetricDefinition> target, String statement, PeriodKind periodKind, UnitKind unitKind, String... metrics) {
        for (String metric : metrics) {
            String[] parts = metric.split(":", 2);
            String key = statement + "_" + parts[0];
            target.put(key, new MetricDefinition(statement, statement + "." + parts[0], parts[1], periodKind, unitKind));
        }
    }

    private enum PeriodKind { INSTANT, DURATION }
    private enum UnitKind { CURRENCY, SHARES, PER_SHARE }
    private record MetricDefinition(String statement, String key, String label, PeriodKind periodKind, UnitKind unitKind) { }
    private record ConceptKey(String taxonomy, String concept) { }
    private record SourceFact(String sourceRecordId, String taxonomy, String concept, String unit, LocalDate start,
            LocalDate end, Integer fiscalYear, String fiscalPeriod, String form, LocalDate filingDate,
            BigDecimal value, String currency, String accession, String sourceUrl, String context) { }
    private record MetricObservation(String statement, String metric, String label, BigDecimal value, String unit,
            String currency, LocalDate start, LocalDate end, String periodKind, String periodType, Integer fiscalYear,
            String fiscalPeriod, String form, LocalDate filingDate, String accession, String sourceUrl, String taxonomy,
            String concept, String context, List<String> sourceRefs, String sourceKey, String formula,
            boolean calculated, String quality) {
        private MetricObservation withQuality(String nextQuality) {
            return new MetricObservation(statement, metric, label, value, unit, currency, start, end, periodKind, periodType,
                    fiscalYear, fiscalPeriod, form, filingDate, accession, sourceUrl, taxonomy, concept, context,
                    sourceRefs, sourceKey, formula, calculated, nextQuality);
        }
    }
}