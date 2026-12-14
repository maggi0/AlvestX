package com.alvestx.marketdata;

import com.alvestx.marketdata.ScreenerMetricRegistry.MetricDefinition;
import com.alvestx.marketdata.StockScreenerRequest.FilterNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class ScreenerFilterCompiler {
    private static final Map<String, String> COMPARISONS = Map.of(
            "GT", ">", "GTE", ">=", "LT", "<", "LTE", "<=", "EQ", "=", "NEQ", "<>");
    private static final Map<String, String> OPTION_METRICS = Map.of(
            "options.call_open_interest", "option_metrics.call_open_interest",
            "options.put_open_interest", "option_metrics.put_open_interest",
            "options.put_call_open_interest_ratio", "option_metrics.put_call_open_interest_ratio",
            "options.call_open_interest_change_percent", "100 * option_metrics.call_open_interest_change_percent");
    private static final Map<String, String> MARKET_PRICE_METRICS = Map.of(
            "market.iex_eod_close", "market_price.close",
            "market.iex_eod_volume", "market_price.volume");
    private static final Set<String> TEXT_METRICS = Set.of("company.ticker", "company.name", "company.exchange");
    private final ScreenerMetricRegistry registry;

    public ScreenerFilterCompiler(ScreenerMetricRegistry registry) { this.registry = registry; }

    public CompiledFilter compile(FilterNode filter) {
        List<Object> parameters = new ArrayList<>();
        int[] nodeCount = {0};
        String sql = compileNode(filter, parameters, 0, nodeCount);
        return new CompiledFilter(sql, List.copyOf(parameters));
    }

    private String compileNode(FilterNode node, List<Object> parameters, int depth, int[] nodeCount) {
        if (node == null || depth > 5 || ++nodeCount[0] > 150) throw new IllegalArgumentException("Filters exceed the allowed depth or condition count");
        if (node.metric() == null || node.metric().isBlank()) {
            String groupOperator = normalize(node.operator());
            if (!groupOperator.equals("AND") && !groupOperator.equals("OR")) {
                throw new IllegalArgumentException("Filter group operator must be AND or OR");
            }
            if (node.conditions() == null || node.conditions().isEmpty() || node.conditions().size() > 40) {
                throw new IllegalArgumentException("Filter groups require 1 to 40 child conditions");
            }
            return node.conditions().stream().map(child -> compileNode(child, parameters, depth + 1, nodeCount))
                    .collect(Collectors.joining(" " + groupOperator + " ", "(", ")"));
        }

        MetricDefinition definition = registry.get(node.metric());
        if (definition == null) throw new IllegalArgumentException("Unsupported screener metric: " + node.metric());
        String operator = normalize(node.operator());
        if (!definition.operators().contains(operator)) throw new IllegalArgumentException("Unsupported operator for " + node.metric());
        if (TEXT_METRICS.contains(node.metric())) return compileText(node, operator, parameters);
        return compileNumeric(node, operator, parameters);
    }

    private static String compileText(FilterNode node, String operator, List<Object> parameters) {
        String column = switch (node.metric()) {
            case "company.ticker" -> "s.ticker";
            case "company.name" -> "c.legal_name";
            case "company.exchange" -> "s.exchange";
            default -> throw new IllegalArgumentException("Unsupported text metric");
        };
        if (operator.equals("IS_NULL")) return column + " IS NULL";
        if (operator.equals("IN")) {
            List<String> values = node.valuesText();
            if (values == null || values.isEmpty() || values.size() > 100) throw new IllegalArgumentException("IN requires 1 to 100 text values");
            parameters.addAll(values);
            return column + " IN (" + placeholders(values.size()) + ")";
        }
        if (operator.equals("EQ") || operator.equals("NEQ")) {
            if (node.valueText() == null || node.valueText().isBlank()) throw new IllegalArgumentException("Text comparison requires valueText");
            parameters.add(node.valueText().trim());
            return column + (operator.equals("EQ") ? " = ?" : " <> ?");
        }
        throw new IllegalArgumentException("Text metrics only support EQ, NEQ, IN, and IS_NULL");
    }

    private String compileNumeric(FilterNode node, String operator, List<Object> parameters) {
        String optionExpression = OPTION_METRICS.get(node.metric());
        if (optionExpression != null) return compileOptionNumeric(node, operator, parameters, optionExpression);
        String priceExpression = MARKET_PRICE_METRICS.get(node.metric());
        if (priceExpression != null) return compileOptionNumeric(node, operator, parameters, priceExpression);
        if (operator.equals("IS_NULL")) {
            parameters.add(node.metric());
            return "NOT EXISTS (SELECT 1 FROM company_metric_latest cm WHERE cm.company_id = c.id AND cm.canonical_metric = ? AND cm.quality_status <> 'CONFLICTING_MAPPING')";
        }
        String expression = registry.get(node.metric()).unit().equals("percent") ? "cm.value * 100" : "cm.value";
        StringBuilder sql = new StringBuilder("EXISTS (SELECT 1 FROM company_metric_latest cm WHERE cm.company_id = c.id AND cm.canonical_metric = ? AND cm.quality_status <> 'CONFLICTING_MAPPING' AND ");
        parameters.add(node.metric());
        if (operator.equals("IN")) {
            List<java.math.BigDecimal> values = node.values();
            if (values == null || values.isEmpty() || values.size() > 100) throw new IllegalArgumentException("IN requires 1 to 100 numeric values");
            sql.append(expression).append(" IN (").append(placeholders(values.size())).append(')');
            parameters.addAll(values);
        } else if (operator.equals("BETWEEN")) {
            if (node.value() == null || node.valueTo() == null || node.value().compareTo(node.valueTo()) > 0) {
                throw new IllegalArgumentException("BETWEEN requires value and valueTo in ascending order");
            }
            sql.append(expression).append(" BETWEEN ? AND ?");
            parameters.add(node.value());
            parameters.add(node.valueTo());
        } else {
            String comparison = COMPARISONS.get(operator);
            if (comparison == null || node.value() == null) throw new IllegalArgumentException("Numeric comparison requires a supported operator and value");
            sql.append(expression).append(' ').append(comparison).append(" ?");
            parameters.add(node.value());
        }
        return sql.append(')').toString();
    }

    private static String compileOptionNumeric(FilterNode node, String operator, List<Object> parameters,
            String expression) {
        if (operator.equals("IS_NULL")) return expression + " IS NULL";
        if (operator.equals("IN")) {
            List<java.math.BigDecimal> values = node.values();
            if (values == null || values.isEmpty() || values.size() > 100) throw new IllegalArgumentException("IN requires 1 to 100 numeric values");
            parameters.addAll(values);
            return expression + " IN (" + placeholders(values.size()) + ")";
        }
        if (operator.equals("BETWEEN")) {
            if (node.value() == null || node.valueTo() == null || node.value().compareTo(node.valueTo()) > 0) {
                throw new IllegalArgumentException("BETWEEN requires value and valueTo in ascending order");
            }
            parameters.add(node.value());
            parameters.add(node.valueTo());
            return expression + " BETWEEN ? AND ?";
        }
        String comparison = COMPARISONS.get(operator);
        if (comparison == null || node.value() == null) throw new IllegalArgumentException("Numeric comparison requires a supported operator and value");
        parameters.add(node.value());
        return expression + " " + comparison + " ?";
    }

    private static String normalize(String value) { return value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT); }
    private static String placeholders(int count) { return java.util.stream.IntStream.range(0, count).mapToObj(ignored -> "?").collect(Collectors.joining(",")); }

    public record CompiledFilter(String sql, List<Object> parameters) { }
}