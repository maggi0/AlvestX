package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.alvestx.marketdata.StockScreenerRequest.FilterNode;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScreenerFilterCompilerTest {
    private final ScreenerFilterCompiler compiler = new ScreenerFilterCompiler(new ScreenerMetricRegistry());

    @Test
    void compilesNestedAndOrFiltersWithBoundPercentAndTextValues() {
        String attackerControlledText = "AAPL' OR 1=1 --";
        FilterNode filters = group("AND", List.of(
                condition("ratios.revenue_yoy_growth", "GT", "20"),
                group("OR", List.of(
                        condition("ratios.current_ratio", "LT", "2"),
                        new FilterNode("EQ", null, "company.ticker", null, null, null, attackerControlledText, null)))));

        ScreenerFilterCompiler.CompiledFilter compiled = compiler.compile(filters);

        assertThat(compiled.sql()).contains("cm.value * 100 > ?", "cm.value < ?", "s.ticker = ?");
        assertThat(compiled.sql()).doesNotContain(attackerControlledText, "1=1");
        assertThat(compiled.parameters()).containsExactly("ratios.revenue_yoy_growth", new BigDecimal("20"),
                "ratios.current_ratio", new BigDecimal("2"), attackerControlledText);
    }

    @Test
    void rejectsUnregisteredMetricsAndUnapprovedOperators() {
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compile(condition("marketCap", "GT", "100")))
                .withMessageContaining("Unsupported screener metric");
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compile(condition("income.revenue", "DROP TABLE", "1")))
                .withMessageContaining("Unsupported operator");
    }

    @Test
    void compilesMissingAndBetweenConditions() {
        FilterNode filters = group("AND", List.of(
                new FilterNode("IS_NULL", null, "cashflow.free_cash_flow", null, null, null, null, null),
                new FilterNode("BETWEEN", null, "balance.total_assets", new BigDecimal("100"), new BigDecimal("500"), null, null, null)));

        ScreenerFilterCompiler.CompiledFilter compiled = compiler.compile(filters);

        assertThat(compiled.sql()).contains("NOT EXISTS", "cm.value BETWEEN ? AND ?");
        assertThat(compiled.parameters()).containsExactly("cashflow.free_cash_flow", "balance.total_assets",
                new BigDecimal("100"), new BigDecimal("500"));
    }

    @Test
    void compilesCallOpenInterestChangeInPercentagePoints() {
        FilterNode filter = condition("options.call_open_interest_change_percent", "GTE", "15");

        ScreenerFilterCompiler.CompiledFilter compiled = compiler.compile(filter);

        assertThat(compiled.sql()).contains("100 * option_metrics.call_open_interest_change_percent >= ?");
        assertThat(compiled.sql()).doesNotContain("company_metric_latest");
        assertThat(compiled.parameters()).containsExactly(new BigDecimal("15"));
        assertThat(new ScreenerMetricRegistry().get("options.call_open_interest").requiresFinancialData()).isFalse();
    }

    private static FilterNode group(String operator, List<FilterNode> conditions) {
        return new FilterNode(operator, conditions, null, null, null, null, null, null);
    }

    private static FilterNode condition(String metric, String operator, String value) {
        return new FilterNode(operator, null, metric, new BigDecimal(value), null, null, null, null);
    }
}