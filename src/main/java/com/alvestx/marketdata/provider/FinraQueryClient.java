package com.alvestx.marketdata.provider;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** OAuth2 client-credentials access to FINRA's public Query API datasets. */
@Component
public class FinraQueryClient {
    private static final Logger log = LoggerFactory.getLogger(FinraQueryClient.class);
    private final ProviderHttp http;
    private final String clientId, clientSecret, baseUrl, authUrl, authMode, apiVersion;
    private final Map<String, Set<String>> metadataFields = new ConcurrentHashMap<>();
    private volatile String accessToken;
    private volatile Instant tokenExpiresAt = Instant.EPOCH;

    public FinraQueryClient(ProviderHttp http,
            @Value("${providers.finra.client-id:}") String clientId,
            @Value("${providers.finra.client-secret:}") String clientSecret,
            @Value("${providers.finra.api-base-url:${FINRA_API_BASE_URL:https://api.finra.org}}") String baseUrl,
            @Value("${providers.finra.auth-url:https://ews.fip.finra.org/fip/rest/ews/oauth2/access_token}") String authUrl,
            @Value("${providers.finra.auth-mode:${FINRA_AUTH_MODE:auto}}") String authMode,
            @Value("${providers.finra.api-version:${FINRA_API_VERSION:1}}") String apiVersion) {
        this.http = http; this.clientId = clientId; this.clientSecret = clientSecret;
        this.baseUrl = baseUrl.replaceAll("/+\\z", ""); this.authUrl = authUrl;
        this.authMode=authMode.toLowerCase(java.util.Locale.ROOT); this.apiVersion=apiVersion;
        if(!Set.of("auto","oauth","none").contains(this.authMode)) throw new IllegalArgumentException("FINRA_AUTH_MODE must be auto, oauth, or none");
    }

    public boolean isConfigured() {
        boolean hasId=!clientId.isBlank(),hasSecret=!clientSecret.isBlank();
        if(hasId!=hasSecret)return false;
        return !authMode.equals("oauth") || hasId;
    }
    public String authMode() {
        if(authMode.equals("none"))return "anonymous";
        return authMode.equals("auto")&&clientId.isBlank()?"anonymous":"oauth";
    }

    public List<JsonNode> query(String dataset, List<String> fields, Map<String, String> equalFilters) {
        return queryFiltered(dataset, fields, equalFilters.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                Map.Entry::getKey, e -> new Filter("equal", e.getValue()))));
    }

    public List<JsonNode> queryFiltered(String dataset, List<String> fields, Map<String, Filter> filtersByField) {
        if (!Set.of("regShoDaily","consolidatedShortInterest").contains(dataset))
            throw new IllegalArgumentException("Unsupported FINRA dataset: "+dataset);
        Set<String> metadata=metadataFields.computeIfAbsent(dataset,this::loadMetadataFields);
        for(String field:fields)if(!metadata.contains(field))throw new IllegalArgumentException("FINRA metadata for "+dataset+" does not contain requested field "+field);
        for(String field:filtersByField.keySet())if(!metadata.contains(field))throw new IllegalArgumentException("FINRA metadata for "+dataset+" does not contain filter field "+field);
        List<JsonNode> all = new ArrayList<>();
        int offset=0,pageLimit=5000;
        while (offset < 500_000) {
            List<Map<String, Object>> filters = filtersByField.entrySet().stream().map(e -> Map.<String, Object>of(
                    "fieldName", e.getKey(), "fieldValue", e.getValue().value(), "compareType", e.getValue().compareType())).toList();
            Map<String, Object> body = Map.of("fields", fields, "compareFilters", filters, "limit", pageLimit, "offset", offset);
            Map<String,String> headers=new java.util.LinkedHashMap<>();
            headers.put("Content-Type","application/json"); headers.put("Accept","application/json"); headers.put("Data-Version",apiVersion);
            String bearer=token(); if(bearer!=null)headers.put("Authorization","Bearer "+bearer);
            String ticker=filtersByField.entrySet().stream()
                    .filter(e->e.getKey().equals("symbolCode")||e.getKey().equals("securitiesInformationProcessorSymbolIdentifier"))
                    .map(e->e.getValue().value()).findFirst().orElse(null);
            ProviderHttp.ProviderResponse exchange=http.postDetailed("FINRA", baseUrl + "/data/group/otcMarket/name/" + dataset,
                    "query-" + dataset, headers, body,ticker);
            JsonNode response=exchange.body();
            if(response==null&&exchange.status()==204){http.recordReceived(exchange.usageId(),0);break;}
            if(response==null)throw new IllegalStateException("FINRA returned an empty response for "+dataset);
            if (response.isArray()) response.forEach(all::add);
            else if (response.path("data").isArray()) response.path("data").forEach(all::add);
            else throw new IllegalStateException("FINRA returned an unexpected response for " + dataset);
            int count = response.isArray() ? response.size() : response.path("data").size();
            String total=exchange.headers().getFirst("Record-Total");
            String responseOffset=exchange.headers().getFirst("Record-Offset");
            String recordLimit=exchange.headers().getFirst("Record-Limit");
            String maxLimit=exchange.headers().getFirst("Record-Max-Limit");
            String pageCount=exchange.headers().getFirst("Total-Records-On-Page");
            if(maxLimit!=null)try{int providerMax=Integer.parseInt(maxLimit);if(providerMax>0)pageLimit=Math.min(5000,providerMax);}catch(NumberFormatException ignored){}
            if(pageCount!=null)try{count=Integer.parseInt(pageCount);}catch(NumberFormatException ignored){}
            http.recordReceived(exchange.usageId(),count);
            if(responseOffset!=null)try{int actualOffset=Integer.parseInt(responseOffset);if(actualOffset!=offset)throw new IllegalStateException("FINRA response offset mismatch: requested="+offset+" returned="+actualOffset);}catch(NumberFormatException ignored){}
            if(recordLimit!=null&&!recordLimit.isBlank()&&maxLimit!=null&&!maxLimit.isBlank())
                log.info("FINRA page dataset={} offset={} records={} recordLimit={} maxLimit={} total={} requestId={} durationMs={}",dataset,offset,count,recordLimit,maxLimit,total,exchange.requestId(),exchange.durationMs());
            if (count == 0) break;
            offset += count;
            if(total!=null)try{if(offset>=Long.parseLong(total))break;}catch(NumberFormatException ignored){}
            if (offset >= 500_000) throw new IllegalStateException("FINRA pagination safety limit reached for "+dataset);
        }
        return all;
    }

    public record Filter(String compareType, String value) { }

    private Set<String> loadMetadataFields(String dataset) {
        Map<String,String> headers=new java.util.LinkedHashMap<>(); headers.put("Accept","application/json");headers.put("Data-Version",apiVersion);
        String bearer=token(); if(bearer!=null)headers.put("Authorization","Bearer "+bearer);
        JsonNode metadata=http.get("FINRA",baseUrl+"/metadata/group/otcMarket/name/"+dataset,"metadata-"+dataset,headers);
        JsonNode fields=metadata.path("fields");
        if(!fields.isArray())throw new IllegalStateException("FINRA metadata response is missing fields for dataset "+dataset);
        Set<String> names=new java.util.HashSet<>(); fields.forEach(field->{String name=field.path("name").asText("");if(!name.isBlank())names.add(name);});
        if(names.isEmpty())throw new IllegalStateException("FINRA metadata response contained no field names for dataset "+dataset);
        return Set.copyOf(names);
    }

    private synchronized String token() {
        if(authMode.equals("none")||(authMode.equals("auto")&&clientId.isBlank()&&clientSecret.isBlank()))return null;
        if(clientId.isBlank()||clientSecret.isBlank())throw new IllegalStateException("FINRA OAuth mode requires both FINRA_API_CLIENT_ID and FINRA_API_CLIENT_SECRET");
        if (accessToken != null && Instant.now().isBefore(tokenExpiresAt.minusSeconds(60))) return accessToken;
        String basic = Base64.getEncoder().encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        JsonNode response = http.post("FINRA", authUrl + "?grant_type=client_credentials", "oauth-token",
                Map.of("Authorization", "Basic " + basic), null);
        accessToken = response.path("access_token").asText(null);
        if (accessToken == null || accessToken.isBlank()) throw new IllegalStateException("FINRA OAuth response did not contain access_token");
        tokenExpiresAt = Instant.now().plusSeconds(Math.max(60, response.path("expires_in").asLong(3600)));
        return accessToken;
    }
}
