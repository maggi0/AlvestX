package com.alvestx.marketdata.provider;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class FinraShortSaleVolumeProvider {
    private final FinraQueryClient client;
    public FinraShortSaleVolumeProvider(FinraQueryClient client) { this.client = client; }
    public boolean isConfigured() { return client.isConfigured(); }
    public List<RegShoDailyRecord> dailyRows(String ticker, String tradingDate) {
        return client.query("regShoDaily", List.of("tradeReportDate", "securitiesInformationProcessorSymbolIdentifier",
                "shortParQuantity", "shortExemptParQuantity", "totalParQuantity", "marketCode", "reportingFacilityCode"),
                Map.of("securitiesInformationProcessorSymbolIdentifier", ticker, "tradeReportDate", tradingDate)).stream().map(RegShoDailyRecord::from).toList();
    }
}
