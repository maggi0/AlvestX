package com.alvestx.marketdata;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class ScreenerMetricRegistry {
    private final Map<String, MetricDefinition> metrics = definitions();

    public List<MetricDefinition> all() { return List.copyOf(metrics.values()); }
    public MetricDefinition get(String identifier) { return metrics.get(identifier); }

    private static Map<String, MetricDefinition> definitions() {
        Map<String, MetricDefinition> result = new LinkedHashMap<>();
        add(result, "company.ticker", "Ticker", "Company", "text", "SEC-mapped security symbol.", false);
        add(result, "company.name", "Company name", "Company", "text", "Company name from SEC company submissions.", false);
        add(result, "company.exchange", "Exchange", "Company", "text", "Listing exchange from the SEC ticker mapping.", false);
        add(result, "market.iex_eod_close", "IEX EOD close", "Market Data", "currency", "Latest valid unadjusted Alpaca IEX daily close; feed is IEX-only and is not consolidated US market pricing.", true, false);
        add(result, "market.iex_eod_volume", "IEX EOD volume", "Market Data", "shares", "Latest valid Alpaca IEX daily share volume; IEX-only volume is not consolidated market volume.", true, false);
        add(result, "options.call_open_interest", "Call open interest", "Options", "contracts", "Latest Alpaca-reported open interest for selected call contracts across the collected SEC universe; unavailable until that security is collected.", true, false);
        add(result, "options.put_open_interest", "Put open interest", "Options", "contracts", "Latest Alpaca-reported open interest for selected put contracts across the collected SEC universe; unavailable until that security is collected.", true, false);
        add(result, "options.put_call_open_interest_ratio", "Put/call open interest", "Options", "ratio", "Put open interest divided by call open interest for selected contracts on the latest reported date.", true, false);
        add(result, "options.call_open_interest_change_percent", "Call OI change %", "Options", "percent", "Latest change in call open interest across contracts present on both reported dates; selected-contract coverage only.", true, false);
        add(result, "income.revenue", "Revenue", "Size", "currency", "SEC trailing-twelve-month revenue when four consecutive standalone quarters are available.", true);
        add(result, "balance.total_assets", "Total assets", "Size", "currency", "Latest reported balance-sheet assets.", true);
        add(result, "balance.cash_and_cash_equivalents", "Cash and cash equivalents", "Financial Health", "currency", "Latest reported cash balance.", true);
        add(result, "balance.short_term_investments", "Short-term investments", "Financial Health", "currency", "Latest reported short-term investments.", true);
        add(result, "balance.total_debt", "Total debt", "Financial Health", "currency", "Current debt plus long-term debt, only when both inputs are available.", true);
        add(result, "ratios.revenue_yoy_growth", "Revenue growth YoY", "Growth", "percent", "TTM revenue growth versus the comparable trailing period one year earlier.", true);
        add(result, "ratios.revenue_qoq_growth", "Revenue growth QoQ", "Growth", "percent", "Standalone quarterly revenue growth versus the preceding fiscal quarter.", true);
        add(result, "ratios.diluted_share_growth", "Diluted share growth", "Capital Allocation", "percent", "Quarterly diluted weighted-average share change versus the comparable prior-year quarter.", true);
        add(result, "ratios.gross_margin", "Gross margin", "Profitability", "percent", "TTM gross profit divided by TTM revenue.", true);
        add(result, "ratios.operating_margin", "Operating margin", "Profitability", "percent", "TTM operating income divided by TTM revenue.", true);
        add(result, "ratios.ebitda_margin", "EBITDA margin", "Profitability", "percent", "TTM operating income plus reported depreciation and amortization, divided by TTM revenue.", true);
        add(result, "ratios.net_profit_margin", "Net profit margin", "Profitability", "percent", "TTM net income divided by TTM revenue.", true);
        add(result, "ratios.return_on_equity", "Return on equity", "Profitability", "percent", "Net income divided by average beginning and ending equity.", true);
        add(result, "ratios.return_on_assets", "Return on assets", "Profitability", "percent", "Net income divided by average beginning and ending assets.", true);
        add(result, "ratios.return_on_invested_capital", "Return on invested capital", "Profitability", "percent", "Available only when tax, debt, equity, and cash inputs pass validation.", true);
        add(result, "cashflow.operating_cash_flow", "Operating cash flow", "Cash Flow", "currency", "TTM SEC-reported operating cash flow.", true);
        add(result, "cashflow.capital_expenditures", "Capital expenditures", "Cash Flow", "currency", "TTM SEC-reported payments to acquire property, plant, and equipment.", true);
        add(result, "cashflow.free_cash_flow", "Free cash flow", "Cash Flow", "currency", "TTM operating cash flow less absolute TTM capital expenditures.", true);
        add(result, "ratios.free_cash_flow_margin", "Free cash flow margin", "Cash Flow", "percent", "TTM free cash flow divided by TTM revenue.", true);
        add(result, "ratios.capital_expenditures_to_revenue", "Capital expenditures / revenue", "Cash Flow", "percent", "Absolute TTM capital expenditures divided by TTM revenue.", true);
        add(result, "cashflow.stock_based_compensation", "Stock-based compensation", "Capital Allocation", "currency", "TTM SEC-reported stock-based compensation.", true);
        add(result, "ratios.stock_based_compensation_to_revenue", "SBC / revenue", "Capital Allocation", "percent", "Stock-based compensation divided by revenue.", true);
        add(result, "cashflow.share_repurchases", "Share repurchases", "Capital Allocation", "currency", "TTM SEC-reported share repurchase payments.", true);
        add(result, "cashflow.dividends_paid", "Dividends paid", "Capital Allocation", "currency", "TTM SEC-reported cash dividends paid.", true);
        add(result, "ratios.current_ratio", "Current ratio", "Financial Health", "ratio", "Total current assets divided by current liabilities.", true);
        add(result, "ratios.quick_ratio", "Quick ratio", "Financial Health", "ratio", "Cash, short-term investments, and receivables divided by current liabilities.", true);
        add(result, "ratios.debt_to_equity", "Debt / equity", "Financial Health", "ratio", "Current and long-term debt divided by equity.", true);
        add(result, "ratios.net_debt", "Net debt", "Financial Health", "currency", "Debt less cash and short-term investments.", true);
        add(result, "ratios.net_debt_to_ebitda", "Net debt / EBITDA", "Financial Health", "ratio", "Net debt divided by positive TTM EBITDA.", true);
        add(result, "ratios.interest_coverage", "Interest coverage", "Financial Health", "ratio", "Operating income divided by absolute interest expense.", true);
        return Map.copyOf(result);
    }

    private static void add(Map<String, MetricDefinition> target, String id, String label, String category,
            String unit, String description, boolean financial) {
        add(target, id, label, category, unit, description, financial, financial);
    }

    private static void add(Map<String, MetricDefinition> target, String id, String label, String category,
            String unit, String description, boolean numeric, boolean requiresFinancialData) {
        target.put(id, new MetricDefinition(id, label, category, unit, description,
                numeric ? List.of("GT", "GTE", "LT", "LTE", "EQ", "NEQ", "BETWEEN", "IN", "IS_NULL")
                        : List.of("EQ", "NEQ", "IN", "IS_NULL"), requiresFinancialData));
    }

    public record MetricDefinition(String id, String label, String category, String unit,
            String description, List<String> operators, boolean requiresFinancialData) { }
}