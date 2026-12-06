package com.alvestx.marketdata.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Shared retry, pacing, and request-audit boundary for external data providers. */
@Component
public class ProviderHttp {
    private static final Logger log = LoggerFactory.getLogger(ProviderHttp.class);
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final Map<String, Long> lastRequestNanos = new ConcurrentHashMap<>();
    private final Map<String, Duration> minimumIntervals;
    private final String secUserAgent;
    @Value("${providers.http.max-retries:3}") private int maxRetries=3;

    public ProviderHttp(RestClient.Builder builder, ObjectMapper objectMapper, JdbcTemplate jdbc,
            @Value("${providers.sec.user-agent:AlvestX research contact@example.com}") String secUserAgent,
            @Value("${providers.sec.minimum-interval:PT0.12S}") Duration secInterval,
            @Value("${providers.tiingo.minimum-interval:PT0.05S}") Duration tiingoInterval,
            @Value("${providers.fmp.minimum-interval:PT0.25S}") Duration fmpInterval,
            @Value("${providers.alpaca.minimum-interval:PT0.10S}") Duration alpacaInterval,
            @Value("${providers.finra.minimum-interval:PT0.25S}") Duration finraInterval) {
        this.restClient = builder.build();
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
        this.secUserAgent = secUserAgent;
        this.minimumIntervals = Map.of("SEC_EDGAR", secInterval, "TIINGO", tiingoInterval, "FMP", fmpInterval,
                "ALPACA", alpacaInterval, "FINRA", finraInterval);
    }

    public JsonNode get(String provider, String url, String endpointLabel, Map<String, String> headers) {
        return getDetailed(provider,url,endpointLabel,headers,null).body();
    }

    public ProviderResponse getDetailed(String provider,String url,String endpointLabel,Map<String,String> headers,String ticker) {
        RuntimeException lastFailure=null;
        int maxAttempts=Math.max(1,maxRetries+1);
        for(int attempt=1;attempt<=maxAttempts;attempt++) {
            pace(provider);long started=System.nanoTime();
            try {
                var entity=restClient.get().uri(URI.create(url)).header("User-Agent",provider.equals("SEC_EDGAR")?secUserAgent:"AlvestX research app")
                        .headers(h->headers.forEach(h::set)).retrieve().toEntity(byte[].class);
                byte[] bytes=entity.getBody()==null?new byte[0]:entity.getBody();long duration=Duration.ofNanos(System.nanoTime()-started).toMillis();
                JsonNode body;
                try { body=bytes.length==0?null:objectMapper.readTree(bytes); }
                catch(Exception malformed) { audit(provider,endpointLabel,entity.getStatusCode().value(),false,bytes.length,"malformed JSON response",duration,requestId(entity.getHeaders()),ticker);throw new IllegalStateException(provider+" returned invalid JSON for "+endpointLabel,malformed); }
                String requestId=requestId(entity.getHeaders());long usageId=audit(provider,endpointLabel,entity.getStatusCode().value(),true,bytes.length,null,duration,requestId,ticker);
                log.info("{} request completed endpoint={} ticker={} status={} durationMs={} responseBytes={} requestId={}",provider,endpointLabel,ticker,entity.getStatusCode().value(),duration,bytes.length,requestId);
                return new ProviderResponse(body,entity.getHeaders(),entity.getStatusCode().value(),duration,bytes.length,requestId,usageId);
            } catch(RestClientResponseException e) {
                int status=e.getStatusCode().value();boolean retryable=status==408||status==429||e.getStatusCode().is5xxServerError();String detail=providerErrorDetail(provider,endpointLabel,e);long duration=Duration.ofNanos(System.nanoTime()-started).toMillis();
                String requestId=requestId(e.getResponseHeaders());audit(provider,endpointLabel,status,false,0,detail==null?e.getStatusText():detail,duration,requestId,ticker);
                if(retryable&&attempt<maxAttempts)log.warn("{} request failed endpoint={} ticker={} status={} durationMs={} requestId={} attempt={}/{} detail={}; retrying",provider,endpointLabel,ticker,status,duration,requestId,attempt,maxAttempts,detail);
                else log.error("{} request failed endpoint={} ticker={} status={} durationMs={} requestId={} attempt={}/{} detail={}; not retrying",provider,endpointLabel,ticker,status,duration,requestId,attempt,maxAttempts,detail);
                lastFailure=new IllegalStateException(provider+" request failed with HTTP "+status+(detail==null?"":": "+detail),e);if(!retryable||attempt==maxAttempts)throw lastFailure;Duration retryAfter=retryAfter(e);pause(retryAfter==null?jitteredBackoff(attempt):retryAfter);
            } catch(org.springframework.web.client.ResourceAccessException e) {
                long duration=Duration.ofNanos(System.nanoTime()-started).toMillis();String detail=provider+" request transport failure ("+e.getClass().getSimpleName()+")";audit(provider,endpointLabel,null,false,0,detail,duration,null,ticker);
                lastFailure=new IllegalStateException(detail,e);if(attempt==maxAttempts)throw lastFailure;pause(jitteredBackoff(attempt));
            } catch(RuntimeException e) { long duration=Duration.ofNanos(System.nanoTime()-started).toMillis();audit(provider,endpointLabel,null,false,0,e.getMessage(),duration,null,ticker);throw e; }
        }
        throw lastFailure==null?new IllegalStateException("Provider request failed"):lastFailure;
    }

    public String getText(String provider, String url, String endpointLabel) {
        return new String(getBytes(provider, url, endpointLabel, Map.of()), java.nio.charset.StandardCharsets.UTF_8);
    }

    public JsonNode post(String provider, String url, String endpointLabel, Map<String, String> headers, Object requestBody) {
        RuntimeException lastFailure = null;
        int maxAttempts=Math.max(1,maxRetries+1);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            pace(provider);long started=System.nanoTime();byte[] body=null;int responseStatus=200;org.springframework.http.HttpHeaders responseHeaders=new org.springframework.http.HttpHeaders();
            try {
                var request = restClient.post().uri(URI.create(url))
                        .header("User-Agent", "AlvestX research app")
                        .headers(h -> headers.forEach(h::set));
                if (requestBody != null) request.body(requestBody);
                var response=request.retrieve().toEntity(byte[].class);
                body=response.getBody();responseHeaders=response.getHeaders();responseStatus=response.getStatusCode().value();
                lastFailure=null;
            } catch (RestClientResponseException e) {
                boolean retryable = e.getStatusCode().value() == 408 || e.getStatusCode().value() == 429 || e.getStatusCode().is5xxServerError();
                String detail = providerErrorDetail(provider, endpointLabel, e);long durationMs=Duration.ofNanos(System.nanoTime()-started).toMillis();String requestId=requestId(e.getResponseHeaders());
                if (retryable && attempt < maxAttempts) log.warn("{} request failed endpoint={} status={} durationMs={} requestId={} attempt={}/{} detail={}; retrying", provider, endpointLabel, e.getStatusCode().value(),durationMs,requestId, attempt, maxAttempts, detail);
                else log.error("{} request failed endpoint={} status={} durationMs={} requestId={} attempt={}/{} detail={}; not retrying", provider, endpointLabel, e.getStatusCode().value(),durationMs,requestId, attempt, maxAttempts, detail);
                audit(provider, endpointLabel, e.getStatusCode().value(), false, 0, detail == null ? e.getStatusText() : detail,durationMs,requestId,null);
                lastFailure = new IllegalStateException(provider + " request failed with HTTP " + e.getStatusCode().value()
                        + (detail == null ? "" : ": " + detail), e);
                if (!retryable || attempt == maxAttempts) throw lastFailure;
                Duration retryAfter = retryAfter(e);
                if (retryAfter != null && retryAfter.compareTo(Duration.ofMinutes(15)) > 0) throw lastFailure;
                if(retryable)pause(retryAfter == null ? jitteredBackoff(attempt) : retryAfter);
            } catch (org.springframework.web.client.ResourceAccessException e) {
                String summary=provider+" request transport failure ("+e.getClass().getSimpleName()+")";
                long durationMs=Duration.ofNanos(System.nanoTime()-started).toMillis();log.warn("{} request transport failure endpoint={} durationMs={} attempt={}/{}; {}",provider,endpointLabel,durationMs,attempt,maxAttempts,attempt<maxAttempts?"retrying":"not retrying");
                audit(provider,endpointLabel,null,false,0,summary,durationMs,null,null);lastFailure=new IllegalStateException(summary,e);
                if(attempt==maxAttempts)throw lastFailure;pause(jitteredBackoff(attempt));
            } catch(RuntimeException e) {
                String summary=provider+" request failed ("+e.getClass().getSimpleName()+")";audit(provider,endpointLabel,null,false,0,summary);throw new IllegalStateException(summary,e);
            }
            if(lastFailure!=null&&attempt<maxAttempts)continue;
            long durationMs=Duration.ofNanos(System.nanoTime()-started).toMillis();String responseId=requestId(responseHeaders);
            try {
                JsonNode parsed=body==null||body.length==0?null:objectMapper.readTree(body);
                audit(provider,endpointLabel,responseStatus,true,body==null?0:body.length,null,durationMs,responseId,null);
                log.info("{} request completed endpoint={} status={} durationMs={} responseBytes={} requestId={}",provider,endpointLabel,responseStatus,durationMs,body==null?0:body.length,responseId);
                return parsed;
            } catch(Exception malformed) {
                audit(provider,endpointLabel,responseStatus,false,body==null?0:body.length,"malformed JSON response",durationMs,responseId,null);
                throw new IllegalStateException(provider+" returned invalid JSON for "+endpointLabel,malformed);
            }
        }
        throw lastFailure == null ? new IllegalStateException("Provider request failed") : lastFailure;
    }

    /** FINRA uses response pagination headers; retain headers and timing instead of discarding them. */
    public ProviderResponse postDetailed(String provider,String url,String endpointLabel,Map<String,String> headers,Object requestBody) {
        return postDetailed(provider,url,endpointLabel,headers,requestBody,null);
    }

    public ProviderResponse postDetailed(String provider,String url,String endpointLabel,Map<String,String> headers,Object requestBody,String ticker) {
        RuntimeException lastFailure=null;
        int maxAttempts=Math.max(1,maxRetries+1);
        for(int attempt=1;attempt<=maxAttempts;attempt++) {
            pace(provider);long started=System.nanoTime();
            try {
                var request=restClient.post().uri(URI.create(url)).header("User-Agent","AlvestX research app")
                        .headers(h->headers.forEach(h::set));
                if(requestBody!=null)request.body(requestBody);
                var entity=request.retrieve().toEntity(byte[].class);
                byte[] bytes=entity.getBody()==null?new byte[0]:entity.getBody();
                long durationMs=Duration.ofNanos(System.nanoTime()-started).toMillis();
                JsonNode json;
                try { json=bytes.length==0?null:objectMapper.readTree(bytes); }
                catch(Exception malformed) {
                audit(provider,endpointLabel,entity.getStatusCode().value(),false,bytes.length,"malformed JSON response",durationMs,requestId(entity.getHeaders()),ticker);
                    throw new IllegalStateException(provider+" returned invalid JSON for "+endpointLabel,malformed);
                }
                String requestId=requestId(entity.getHeaders());
                long usageId=audit(provider,endpointLabel,entity.getStatusCode().value(),true,bytes.length,null,durationMs,requestId,ticker);
                log.info("{} request completed endpoint={} ticker={} status={} durationMs={} responseBytes={} requestId={}",provider,endpointLabel,ticker,entity.getStatusCode().value(),durationMs,bytes.length,requestId);
        return new ProviderResponse(json,entity.getHeaders(),entity.getStatusCode().value(),durationMs,bytes.length,requestId,usageId);
            } catch(RestClientResponseException e) {
                int status=e.getStatusCode().value();boolean retryable=status==408||status==429||e.getStatusCode().is5xxServerError();
                String detail=providerErrorDetail(provider,endpointLabel,e);String requestId=requestId(e.getResponseHeaders());
                long durationMs=Duration.ofNanos(System.nanoTime()-started).toMillis();
                audit(provider,endpointLabel,status,false,0,detail==null?e.getStatusText():detail,durationMs,requestId,ticker);
                if(retryable&&attempt<maxAttempts)log.warn("{} request failed endpoint={} ticker={} status={} durationMs={} requestId={} attempt={}/{} detail={}; retrying",provider,endpointLabel,ticker,status,durationMs,requestId,attempt,maxAttempts,detail);
                else log.error("{} request failed endpoint={} ticker={} status={} durationMs={} requestId={} attempt={}/{} detail={}; not retrying",provider,endpointLabel,ticker,status,durationMs,requestId,attempt,maxAttempts,detail);
                lastFailure=new IllegalStateException(provider+" request failed with HTTP "+status+(detail==null?"":": "+detail),e);
                if(!retryable||attempt==maxAttempts)throw lastFailure;
                Duration retryAfter=retryAfter(e);pause(retryAfter==null?jitteredBackoff(attempt):retryAfter);
            } catch(org.springframework.web.client.ResourceAccessException e) {
                long durationMs=Duration.ofNanos(System.nanoTime()-started).toMillis();
                String detail=provider+" request transport failure ("+e.getClass().getSimpleName()+")";
                audit(provider,endpointLabel,null,false,0,detail,durationMs,null,ticker);
                log.warn("{} request transport failure endpoint={} ticker={} durationMs={} attempt={}/{}; {}",provider,endpointLabel,ticker,durationMs,attempt,maxAttempts,attempt<maxAttempts?"retrying":"not retrying");
                lastFailure=new IllegalStateException(detail,e);if(attempt==maxAttempts)throw lastFailure;pause(jitteredBackoff(attempt));
            } catch(RuntimeException e) {
                long durationMs=Duration.ofNanos(System.nanoTime()-started).toMillis();
                audit(provider,endpointLabel,null,false,0,e.getMessage(),durationMs,null,ticker);
                throw e;
            }
        }
        throw lastFailure==null?new IllegalStateException("Provider request failed"):lastFailure;
    }

    public record ProviderResponse(JsonNode body,org.springframework.http.HttpHeaders headers,int status,
            long durationMs,long responseBytes,String requestId,long usageId) { }

    private byte[] getBytes(String provider, String url, String endpointLabel, Map<String, String> headers) {
        RuntimeException lastFailure = null;
        int maxAttempts=Math.max(1,maxRetries+1);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            pace(provider);
            try {
                byte[] body = restClient.get().uri(URI.create(url))
                        .header("User-Agent", provider.equals("SEC_EDGAR") ? secUserAgent : "AlvestX research app")
                        .headers(h -> headers.forEach(h::set))
                        .retrieve().body(byte[].class);
                audit(provider, endpointLabel, 200, true, body == null ? 0 : body.length, null);
                return body == null ? new byte[0] : body;
            } catch (RestClientResponseException e) {
                boolean retryable = e.getStatusCode().value() == 408 || e.getStatusCode().value() == 429 || e.getStatusCode().is5xxServerError();
                String detail=providerErrorDetail(provider,endpointLabel,e);
                if (retryable && attempt < maxAttempts) log.warn("{} request failed endpoint={} status={} attempt={}/{} detail={}; retrying", provider, endpointLabel, e.getStatusCode().value(), attempt, maxAttempts, detail);
                else log.error("{} request failed endpoint={} status={} attempt={}/{} detail={}; not retrying", provider, endpointLabel, e.getStatusCode().value(), attempt, maxAttempts, detail);
                audit(provider, endpointLabel, e.getStatusCode().value(), false, 0, detail==null?e.getStatusText():detail);
                lastFailure = new IllegalStateException(provider + " request failed with HTTP " + e.getStatusCode().value()
                        + (detail==null?"":": "+detail), e);
                if (!retryable || attempt == maxAttempts) throw lastFailure;
                Duration retryAfter = retryAfter(e);
                if (retryAfter != null && retryAfter.compareTo(Duration.ofMinutes(15)) > 0) throw lastFailure;
                pause(retryAfter == null ? jitteredBackoff(attempt) : retryAfter);
                continue;
            } catch (org.springframework.web.client.ResourceAccessException e) {
                log.warn("{} request transport failure endpoint={} attempt={}/{}; {}", provider, endpointLabel, attempt, maxAttempts, attempt<maxAttempts?"retrying":"not retrying");
                String summary = provider + " request transport failure (" + e.getClass().getSimpleName() + ")";
                audit(provider, endpointLabel, null, false, 0, summary);
                lastFailure = new IllegalStateException(summary, e);
                if (attempt == maxAttempts) throw lastFailure;
                pause(jitteredBackoff(attempt));
            } catch (RuntimeException e) {
                String summary = provider + " request failed (" + e.getClass().getSimpleName() + ")";
                audit(provider, endpointLabel, null, false, 0, summary);
                throw new IllegalStateException(summary,e);
            }
        }
        throw lastFailure == null ? new IllegalStateException("Provider request failed") : lastFailure;
    }

    private synchronized void pace(String provider) {
        long interval = minimumIntervals.getOrDefault(provider, Duration.ZERO).toNanos();
        long now = System.nanoTime();
        long previous = lastRequestNanos.getOrDefault(provider, 0L);
        long wait = interval - (now - previous);
        if (wait > 0) pause(Duration.ofNanos(wait));
        lastRequestNanos.put(provider, System.nanoTime());
    }

    private void audit(String provider, String endpoint, Integer status, boolean success, long bytes, String error) {
        String safeError = error == null ? null : error.substring(0, Math.min(error.length(), 1000));
        jdbc.update("INSERT INTO provider_api_usage(provider, endpoint, http_status, success, response_bytes, error_summary) VALUES (?, ?, ?, ?, ?, ?)",
                provider, endpoint, status, success, bytes, safeError);
    }

    private long audit(String provider,String endpoint,Integer status,boolean success,long bytes,String error,long durationMs,String requestId,String ticker) {
        String safeError=error==null?null:error.substring(0,Math.min(error.length(),1000));
        return jdbc.queryForObject("INSERT INTO provider_api_usage(provider,endpoint,http_status,success,response_bytes,error_summary,request_duration_ms,provider_request_id,ticker,estimated_api_usage) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class,provider,endpoint,status,success,bytes,safeError,durationMs,requestId,ticker,1);
    }

    public void recordReceived(long usageId,int count) { jdbc.update("UPDATE provider_api_usage SET records_received=? WHERE id=?",count,usageId); }
    public void markResponseValidationFailure(long usageId,String detail) {
        String safe=detail==null?"invalid provider response":detail.substring(0,Math.min(detail.length(),1000));
        jdbc.update("UPDATE provider_api_usage SET success=false,error_summary=? WHERE id=?",safe,usageId);
        log.error("Provider response validation failed usageId={} reason={}",usageId,safe);
    }
    private static String requestId(org.springframework.http.HttpHeaders headers) {
        if(headers==null)return null;
        for(String name:java.util.List.of("FINRA-api-request-id","X-Request-ID","X-Correlation-ID","X-Request-Id")) {
            String value=headers.getFirst(name);if(value!=null&&!value.isBlank())return value;
        }
        return null;
    }

    private static Duration jitteredBackoff(int attempt) {
        long base=250L*(1L<<(attempt-1));long lower=Math.max(1,base/2);
        return Duration.ofMillis(java.util.concurrent.ThreadLocalRandom.current().nextLong(lower,base+1));
    }

    private static Duration retryAfter(RestClientResponseException exception) {
        if (exception.getResponseHeaders() == null) return null;
        String header = exception.getResponseHeaders().getFirst("Retry-After");
        if (header == null || header.isBlank()) return null;
        try { return Duration.ofSeconds(Math.max(0, Long.parseLong(header.trim()))); }
        catch (NumberFormatException ignored) {
            try {
                java.time.Instant retryAt = java.time.ZonedDateTime.parse(header, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                return Duration.between(java.time.Instant.now(), retryAt).isNegative()
                        ? Duration.ZERO : Duration.between(java.time.Instant.now(), retryAt);
            } catch (RuntimeException invalidDate) { return null; }
        }
    }

    /** Extract only FINRA's structured OAuth error description, never its response body or credentials. */
    private String providerErrorDetail(String provider, String endpoint, RestClientResponseException exception) {
        if (!"FINRA".equals(provider) && !"FMP".equals(provider)) return null;
        try {
            JsonNode body = objectMapper.readTree(exception.getResponseBodyAsString());
            String code = firstText(body, "error", "error_code", "Error Code");
            String description = firstText(body, "error_description", "error_message", "message", "detail", "Error Message");
            String detail = code == null ? description : description == null ? code : code + ": " + description;
            String providerName="FINRA".equals(provider)?"FINRA":"FMP";
            return detail == null ? providerName + " returned an error response without a structured description" : detail.substring(0, Math.min(detail.length(), 500));
        } catch (Exception ignored) {
            return provider + " returned an unstructured error response";
        }
    }

    private static String firstText(JsonNode node, String... names) {
        for (String name : names) if (node.path(name).isTextual() && !node.path(name).asText().isBlank()) return node.path(name).asText();
        return null;
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(Math.max(1, duration.toMillis()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while pacing provider requests", e);
        }
    }

}
