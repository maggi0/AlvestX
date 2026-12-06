package com.alvestx.fundamentals.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.alvestx.marketdata.provider.ProviderHttp;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class FmpAdapterTest {
    private final ProviderHttp http = Mockito.mock(ProviderHttp.class);

    @Test
    void requestsOnlyAnExplicitlyConfiguredEndpointAndMapsItsResponse() throws Exception {
        FmpAdapter adapter = new FmpAdapter(http, "https://fmp.test/stable", "fixture-key", "profile,ratios-ttm");
        JsonNode response = new ObjectMapper().readTree("[{\"symbol\":\"AAPL\",\"companyName\":\"Apple Inc.\",\"currency\":\"USD\"}]");
        when(http.getDetailed(eq("FMP"), eq("https://fmp.test/stable/profile?symbol=AAPL&apikey=fixture-key"), eq("/profile"), eq(Map.of()),eq("AAPL")))
                .thenReturn(new ProviderHttp.ProviderResponse(response,new HttpHeaders(),200,5,response.toString().length(),"fixture",1));

        var mapped = adapter.fetch("AAPL", adapter.endpoints().getFirst());

        assertEquals("profile", mapped.endpoint());
        assertEquals("Apple Inc.", mapped.records().getFirst().path("companyName").asText());
        assertEquals(2, adapter.endpoints().size());
    }
}
