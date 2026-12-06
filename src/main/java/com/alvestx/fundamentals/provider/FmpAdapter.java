package com.alvestx.fundamentals.provider;

import com.alvestx.marketdata.provider.ProviderHttp;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** FMP is optional. Only explicitly configured endpoint paths are requested. */
@Component
public class FmpAdapter {
    private final ProviderHttp http;
    private final String baseUrl;
    private final String apiKey;
    private final List<String> endpoints;

    public FmpAdapter(ProviderHttp http,
            @Value("${providers.fmp.base-url:https://financialmodelingprep.com/stable}") String baseUrl,
            @Value("${providers.fmp.api-key:}") String apiKey,
            @Value("${providers.fmp.endpoints:}") String endpointSetting) {
        this.http = http;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.endpoints = endpointSetting.isBlank() ? List.of() : java.util.Arrays.stream(endpointSetting.split(","))
                .map(String::trim).filter(value -> !value.isBlank()).map(value -> value.startsWith("/") ? value.substring(1) : value).toList();
    }

    public boolean isConfigured() { return !apiKey.isBlank() && !endpoints.isEmpty(); }
    public List<String> endpoints() { return endpoints; }

    public EndpointResponse fetch(String ticker, String configuredEndpoint) {
        if (!isConfigured()) return new EndpointResponse(configuredEndpoint, List.of());
        String endpoint = configuredEndpoint.trim();
        if (endpoint.contains("..") || endpoint.startsWith("http") || endpoint.contains("#")) {
            throw new IllegalArgumentException("FMP endpoints must be relative documented paths");
        }
        String path = endpoint.split("\\?", 2)[0];
        String separator = endpoint.contains("?") ? "&" : "?";
        String url = baseUrl + "/" + endpoint + separator + "symbol=" + URLEncoder.encode(ticker, StandardCharsets.UTF_8)
                + "&apikey=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
        ProviderHttp.ProviderResponse exchange=http.getDetailed("FMP", url, "/" + path, Map.of(),ticker);
        JsonNode response=exchange.body();
        if(response==null)throw new IllegalStateException("FMP returned an empty response for "+path);
        List<JsonNode> rows = new ArrayList<>();
        if (response.isArray()) response.forEach(rows::add);
        else if (response.isObject()) {
            JsonNode error=response.findValue("Error Message");
            if(error==null) error=response.findValue("error");
            if(error==null) error=response.findValue("error_message");
            if(error!=null&&!error.isNull()&&!error.asText().isBlank()) {
                String detail="FMP returned an API error: "+error.asText().substring(0,Math.min(400,error.asText().length()));
                http.markResponseValidationFailure(exchange.usageId(),detail);
                throw new IllegalStateException(detail);
            }
            rows.add(response);
        } else if (response!=null&&!response.isNull()&&!response.isMissingNode()) {
            { String detail="FMP returned an unexpected response structure for "+path;http.markResponseValidationFailure(exchange.usageId(),detail);throw new IllegalStateException(detail); }
        }
        for(JsonNode row:rows){
            String returnedSymbol=row.path("symbol").asText("");
            if(!returnedSymbol.isBlank()&&!ticker.equalsIgnoreCase(returnedSymbol))
                {String detail="FMP response symbol did not match requested ticker "+ticker;http.markResponseValidationFailure(exchange.usageId(),detail);throw new IllegalStateException(detail);}
        }
        http.recordReceived(exchange.usageId(),rows.size());
        return new EndpointResponse(path, rows);
    }

    public record EndpointResponse(String endpoint, List<JsonNode> records) { }
}
