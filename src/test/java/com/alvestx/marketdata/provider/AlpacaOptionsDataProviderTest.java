package com.alvestx.marketdata.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AlpacaOptionsDataProviderTest {
    private final ObjectMapper mapper=new ObjectMapper();
    @Test void requestsHistoricalDailyBarsWithNewYorkDateBoundsWithoutFeedParameterAndPaginates() throws Exception {
        ProviderHttp http=mock(ProviderHttp.class);
        when(http.get(eq("ALPACA"),contains("page_token"),eq("options-daily-bars"),anyMap()))
                .thenReturn(mapper.readTree("{\"bars\":{\"AAPL260115C00100000\":[{\"t\":\"2026-12-04T05:00:00Z\",\"v\":12,\"n\":2,\"vw\":4.5}]}}"));
        when(http.get(eq("ALPACA"),argThat((String url)->url.contains("options/bars")&&!url.contains("page_token")),eq("options-daily-bars"),anyMap()))
                .thenReturn(mapper.readTree("{\"bars\":{},\"next_page_token\":\"next\"}"));
        AlpacaOptionsDataProvider provider=new AlpacaOptionsDataProvider(http,"key","secret","https://data.alpaca.markets","https://api.alpaca.markets");
        Map<String,JsonNode> bars=provider.dailyBars(java.util.List.of("AAPL260115C00100000"),"2026-12-04");
        assertThat(provider.isConfigured()).isTrue(); assertThat(provider.historicalBarsFeedType()).isEqualTo("not_reported");
        assertThat(bars.get("AAPL260115C00100000").path("vw").asDouble()).isEqualTo(4.5);
        verify(http,times(2)).get(eq("ALPACA"),argThat((String url)->url.contains("timeframe=1Day")
                &&url.contains("start=2026-12-04T05%3A00%3A00Z")&&url.contains("end=2026-12-05T05%3A00%3A00Z")
                &&!url.contains("feed=")),eq("options-daily-bars"),anyMap());
    }

    @Test void supportsMissingOptionalFieldsWithoutFillingThem() throws Exception {
        ProviderHttp http=mock(ProviderHttp.class);
        when(http.get(anyString(),anyString(),anyString(),anyMap())).thenReturn(mapper.readTree("{\"bars\":{\"X\":[{\"t\":\"2026-12-04T05:00:00Z\",\"v\":0}]}}"));
        var provider=new AlpacaOptionsDataProvider(http,"key","secret","https://data.alpaca.markets","https://api.alpaca.markets");
        assertThat(provider.dailyBars(java.util.List.of("X"),"2026-12-04").get("X").has("vw")).isFalse();
    }
}
