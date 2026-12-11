package com.alvestx.marketdata.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ProviderHttpRetryTest {
    @Test void retriesStreamProcessingInterruptedByIoFailure() {
        RestClient.Builder builder=RestClient.builder();
        MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
        server.expect(org.springframework.test.web.client.ExpectedCount.once(),requestTo("https://provider.test/archive"))
                .andRespond(withSuccess("partial",org.springframework.http.MediaType.TEXT_PLAIN));
        server.expect(org.springframework.test.web.client.ExpectedCount.once(),requestTo("https://provider.test/archive"))
                .andRespond(withSuccess("complete",org.springframework.http.MediaType.TEXT_PLAIN));
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        doReturn(1L).when(jdbc).queryForObject(anyString(),eq(Long.class),any(Object[].class));
        ProviderHttp http=new ProviderHttp(builder,new ObjectMapper(),jdbc,"Agent contact@example.com",Duration.ZERO,Duration.ZERO,Duration.ZERO,Duration.ZERO);
        AtomicInteger attempts=new AtomicInteger();

        var result=http.getStream("SEC_EDGAR","https://provider.test/archive","fixture",Map.of(),body->{
            if(attempts.getAndIncrement()==0) throw new IllegalStateException("interrupted",new IOException("closed"));
            try { return new String(body.inputStream().readAllBytes(),StandardCharsets.UTF_8); }
            catch(IOException e) { throw new IllegalStateException(e); }
        });

        assertThat(result.value()).isEqualTo("complete");
        assertThat(attempts).hasValue(2);
        server.verify();
    }
    @Test void retriesRateLimitedRequestsAndReturnsTheEventualPayload() {
        RestClient.Builder builder=RestClient.builder();
        MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
        server.expect(org.springframework.test.web.client.ExpectedCount.once(),requestTo("https://provider.test/eod"))
                .andExpect(method(HttpMethod.GET)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After","0"));
        server.expect(org.springframework.test.web.client.ExpectedCount.once(),requestTo("https://provider.test/eod"))
                .andExpect(method(HttpMethod.GET)).andRespond(withSuccess("{\"ok\":true}",org.springframework.http.MediaType.APPLICATION_JSON));
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        doReturn(1L).when(jdbc).queryForObject(anyString(),eq(Long.class),any(Object[].class));
        ProviderHttp http=new ProviderHttp(builder,new ObjectMapper(),jdbc,"Agent contact@example.com",Duration.ZERO,Duration.ZERO,Duration.ZERO,Duration.ZERO);
        assertThat(http.get("ALPACA","https://provider.test/eod","fixture",Map.of()).path("ok").asBoolean()).isTrue();
        server.verify();
    }

    @Test void includesStructuredAlpacaErrorWithoutExposingTheResponseBody() {
        RestClient.Builder builder=RestClient.builder();
        MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
        server.expect(org.springframework.test.web.client.ExpectedCount.once(),requestTo("https://provider.test/options/bars"))
                .andExpect(method(HttpMethod.GET)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("{\"message\":\"invalid option symbol\",\"ignored\":\"sensitive detail\"}")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON));
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        doReturn(1L).when(jdbc).queryForObject(anyString(),eq(Long.class),any(Object[].class));
        ProviderHttp http=new ProviderHttp(builder,new ObjectMapper(),jdbc,"Agent contact@example.com",Duration.ZERO,Duration.ZERO,Duration.ZERO,Duration.ZERO);

        assertThatThrownBy(()->http.get("ALPACA","https://provider.test/options/bars","options-daily-bars",Map.of()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("invalid option symbol")
                .hasMessageNotContaining("sensitive detail");
        server.verify();
    }
}
