package com.alvestx.marketdata;

import com.alvestx.marketdata.ScreenerSavedScreenService.ScreenDefinition;
import com.alvestx.marketdata.StockScreenerRequest.FilterNode;
import com.alvestx.marketdata.StockScreenerRequest.Sort;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ScreenerPresetRegistry {
    private final List<Preset> presets;

    public ScreenerPresetRegistry() {
        presets = List.of(
                unavailable("high-growth-improving-margins", "High Growth + Improving Margins",
                        "Requires comparable historical margin trends, which are not exposed by the current screener projection."),
                unavailable("profitable-small-caps", "Profitable Small Caps",
                        "Requires broad current market capitalization coverage; it is not collected for the SEC universe."),
                unavailable("high-fcf-yield", "High FCF Yield",
                        "Requires market capitalization aligned to the financial period; broad current prices are unavailable."),
                available("strong-balance-sheet-growth", "Strong Balance Sheet + Growth",
                        "Current ratio above 1.5 and trailing revenue growth above 10%; both are source-backed SEC metrics.",
                        condition("ratios.current_ratio", "GT", "1.5"),
                        condition("ratios.revenue_yoy_growth", "GT", "10")),
                unavailable("insider-buying", "Insider Buying",
                        "Requires market-wide Form 4 transaction classification and aggregation, which are not available in the screener."),
                unavailable("low-valuation-positive-growth", "Low Valuation + Positive Growth",
                        "Requires price-based valuation multiples that are unavailable without broad market prices."),
                available("high-revenue-growth-low-dilution", "High Revenue Growth + Low Dilution",
                        "Trailing revenue growth above 20% and diluted share growth below 5%; filters use percentage points.",
                        condition("ratios.revenue_yoy_growth", "GT", "20"),
                        condition("ratios.diluted_share_growth", "LT", "5")),
                unavailable("founder-led-growth", "Founder-Led Growth Companies",
                        "Founder roles and current ownership are not collected as market-wide normalized metrics."),
                unavailable("improving-profitability", "Improving Profitability",
                        "Requires comparable historical margin observations; current screener metrics are latest projections."),
                unavailable("emerging-technology", "Emerging Technology Companies",
                        "Consistent sector and industry classifications are not currently present in the SEC universe."));
    }

    public List<Preset> all() { return presets; }

    private static Preset available(String id, String name, String description, FilterNode... conditions) {
        FilterNode filters = new FilterNode("AND", List.of(conditions), null, null, null, null, null, null);
        ScreenDefinition definition = new ScreenDefinition(null, null, filters,
                new Sort("ratios.revenue_yoy_growth", "DESC"),
                List.of("income.revenue", "ratios.revenue_yoy_growth", "ratios.gross_margin",
                        "ratios.operating_margin", "ratios.diluted_share_growth"), false, null);
        return new Preset(id, name, description, true, null, definition);
    }

    private static Preset unavailable(String id, String name, String reason) {
        return new Preset(id, name, "Built-in screen preset.", false, reason, null);
    }

    private static FilterNode condition(String metric, String operator, String value) {
        return new FilterNode(operator, null, metric, new BigDecimal(value), null, null, null, null);
    }

    public record Preset(String id, String name, String description, boolean available,
            String unavailableReason, ScreenDefinition definition) { }
}