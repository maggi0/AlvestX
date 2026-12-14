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

    @Test void fetchesExactDateUnderlyingBarsWithConfiguredIexFeed() throws Exception {
        ProviderHttp http=mock(ProviderHttp.class);
        when(http.get(eq("ALPACA"),argThat((String url)->url.contains("/v2/stocks/bars")&&url.contains("symbols=NVDA")),
                eq("underlying-daily-bars"),anyMap())).thenReturn(mapper.readTree(
                "{\"bars\":{\"NVDA\":[{\"t\":\"2026-12-07T21:00:00Z\",\"o\":245,\"h\":252,\"l\":244,\"c\":250,\"v\":123456}]}}"));
        AlpacaOptionsDataProvider provider=new AlpacaOptionsDataProvider(http,"key","secret","https://data.alpaca.markets","https://api.alpaca.markets");

        JsonNode bar=provider.underlyingDailyBar("NVDA","2026-12-07");

        assertThat(bar.path("c").decimalValue()).isEqualByComparingTo("250");
        assertThat(provider.stockBarsFeedType()).isEqualTo("iex");
        verify(http).get(eq("ALPACA"),argThat((String url)->url.contains("symbols=NVDA")&&url.contains("timeframe=1Day")
                &&url.contains("start=2026-12-07T05%3A00%3A00Z")&&url.contains("end=2026-12-08T05%3A00%3A00Z")
                &&url.contains("adjustment=raw")&&url.contains("feed=iex")),eq("underlying-daily-bars"),anyMap());
    }

    @Test void requestsMultiSymbolIexStockBarsAndPaginates() throws Exception {
        ProviderHttp http=mock(ProviderHttp.class);
        when(http.get(eq("ALPACA"),contains("page_token="),eq("market-wide-stock-daily-bars"),anyMap()))
                .thenReturn(mapper.readTree("""
                        {"bars":{"MSFT":[{"t":"2026-12-07T21:00:00Z","o":40,"h":42,"l":39,"c":41,"v":200}]}}
                        """));
        when(http.get(eq("ALPACA"),argThat((String url)->url.contains("/v2/stocks/bars")&&!url.contains("page_token=")),
                eq("market-wide-stock-daily-bars"),anyMap())).thenReturn(mapper.readTree("""
                {"bars":{"AAPL":[{"t":"2026-12-07T21:00:00Z","o":10,"h":12,"l":9,"c":11,"v":100}]},"next_page_token":"next"}
                """));
        AlpacaOptionsDataProvider provider=new AlpacaOptionsDataProvider(http,"key","secret","https://data.alpaca.markets","https://api.alpaca.markets");

        Map<String,JsonNode> bars=provider.stockDailyBars(java.util.List.of("AAPL","MSFT"),"2026-12-07");

        assertThat(bars.keySet()).containsExactly("AAPL","MSFT");
        assertThat(bars.get("AAPL").path("c").decimalValue()).isEqualByComparingTo("11");
        verify(http,times(2)).get(eq("ALPACA"),argThat((String url)->url.contains("/v2/stocks/bars")
                &&url.contains("symbols=AAPL%2CMSFT")&&url.contains("feed=iex")&&url.contains("adjustment=raw")
                &&url.contains("start=2026-12-07T05%3A00%3A00Z")&&url.contains("end=2026-12-08T05%3A00%3A00Z")),
                eq("market-wide-stock-daily-bars"),anyMap());
    }
}
