package com.alvestx.marketdata;

import java.math.BigDecimal;
import java.util.List;

public record StockScreenerRequest(String search, List<String> exchanges, FilterNode filters, Sort sort,
        Integer page, Integer size, Boolean requireFinancialData, List<String> requiredMetrics) {
    public record FilterNode(String operator, List<FilterNode> conditions, String metric,
            BigDecimal value, BigDecimal valueTo, List<BigDecimal> values,
            String valueText, List<String> valuesText) { }

    public record Sort(String metric, String direction) { }
}