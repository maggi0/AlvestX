package com.alvestx.marketdata.provider;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class FinraShortInterestProvider {
    private final FinraQueryClient client;
    public FinraShortInterestProvider(FinraQueryClient client) { this.client = client; }
    public boolean isConfigured() { return client.isConfigured(); }
    public List<ConsolidatedShortInterestRecord> recentRows(String ticker, String settlementDateFrom) {
        return client.queryFiltered("consolidatedShortInterest", List.of("accountingYearMonthNumber", "symbolCode", "marketClassCode",
                "currentShortPositionQuantity", "previousShortPositionQuantity", "averageDailyVolumeQuantity",
                "daysToCoverQuantity", "revisionFlag", "changePercent", "changePreviousNumber", "settlementDate",
                "issuerServicesGroupExchangeCode", "issueName"),
                Map.of("symbolCode", new FinraQueryClient.Filter("equal", ticker),
                        // FINRA documents `greater` rather than `greater_or_equal`; subtract one day
                        // so the requested lower-bound date is still included.
                        "settlementDate", new FinraQueryClient.Filter("greater", java.time.LocalDate.parse(settlementDateFrom).minusDays(1).toString()))).stream().map(ConsolidatedShortInterestRecord::from).toList();
    }
}
