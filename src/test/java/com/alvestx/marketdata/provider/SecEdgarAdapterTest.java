package com.alvestx.marketdata.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class SecEdgarAdapterTest {
    private final ProviderHttp http = Mockito.mock(ProviderHttp.class);
    private final SecEdgarAdapter adapter = new SecEdgarAdapter(http, "https://data.test", "https://sec.test/tickers.json");

    @Test
    void mapsTickerDirectoryRecordsAndPadsCik() throws Exception {
        JsonNode response = new ObjectMapper().readTree("""
                [{"cik":320193,"name":"Apple Inc.","ticker":"AAPL","exchange":"Nasdaq"}]
                """);
        when(http.get(eq("SEC_EDGAR"), eq("https://sec.test/tickers.json"), eq("/files/company_tickers_exchange.json"), eq(Map.of())))
                .thenReturn(response);

        var records = adapter.companyDirectory();

        assertEquals(1, records.size());
        assertEquals("0000320193", records.getFirst().cik());
        assertEquals("AAPL", records.getFirst().ticker());
        assertEquals("Nasdaq", records.getFirst().exchange());
    }

    @Test
    void parsesRecentFilingArraysIntoAccessionRecords() throws Exception {
        JsonNode response = new ObjectMapper().readTree("""
                {"filings":{"recent":{"accessionNumber":["0000320193-26-000001"],"form":["10-Q"],
                 "filingDate":["2026-12-03"],"reportDate":["2026-09-26"],"primaryDocument":["quarter.xml"]}}}
                """);
        when(http.get(eq("SEC_EDGAR"), eq("https://data.test/submissions/CIK0000320193.json"),
                eq("/submissions/CIK0000320193.json"), eq(Map.of()))).thenReturn(response);

        var records = adapter.recentFilings("0000320193");

        assertEquals(1, records.size());
        assertEquals("10-Q", records.getFirst().form());
        assertEquals("https://www.sec.gov/Archives/edgar/data/320193/000032019326000001/quarter.xml", records.getFirst().url());
    }
}
