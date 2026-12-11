package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alvestx.fundamentals.ProviderConflictService;
import com.alvestx.marketdata.provider.SecEdgarAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class SecCompanyFactsPersistenceTest {
    @Test
    void preservesLongXbrlConceptNamesWithoutTruncation() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<Object[]> capturedFacts = new ArrayList<>();
        when(jdbc.batchUpdate(anyString(), any(List.class))).thenAnswer(invocation -> {
            List<?> rows = invocation.getArgument(1);
            rows.forEach(row -> capturedFacts.add(((Object[]) row).clone()));
            int[] counts = new int[rows.size()];
            Arrays.fill(counts, 1);
            return counts;
        });
        ObjectMapper mapper = new ObjectMapper();
        SecIngestionService ingestion = new SecIngestionService(jdbc, mock(SecEdgarAdapter.class),
                mock(IngestionAuditService.class), mapper,
                Clock.fixed(Instant.parse("2026-12-07T14:25:00Z"), ZoneOffset.UTC),
                mock(ProviderConflictService.class), mock(SecFinancialMetricService.class));
        String conceptName = "CustomDisclosure" + "X".repeat(220);
        ObjectNode root = mapper.createObjectNode();
        ObjectNode concept = root.putObject("facts").putObject("custom").putObject(conceptName);
        concept.putObject("units").putArray("USD").addObject()
                .put("accn", "0000313838-26-000001").put("form", "10-Q").put("filed", "2026-11-02")
                .put("start", "2026-07-01").put("end", "2026-09-30").put("fy", 2026).put("fp", "Q3").put("val", 1);

        assertThat(ingestion.storeCompanyFacts(1, "0000313838", root)).isEqualTo(1);
        assertThat(capturedFacts.getFirst()[4]).isEqualTo(conceptName);
    }
    @Test
    void storesSourceFactsIdempotentlyForACompanyPayload() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AtomicInteger call = new AtomicInteger();
        List<Object[]> capturedFacts = new ArrayList<>();
        when(jdbc.batchUpdate(anyString(), any(List.class))).thenAnswer(invocation -> {
            List<?> rows = invocation.getArgument(1);
            rows.forEach(row -> capturedFacts.add(((Object[]) row).clone()));
            int[] counts = new int[rows.size()];
            Arrays.fill(counts, call.getAndIncrement() == 0 ? 1 : 0);
            return counts;
        });
        SecIngestionService ingestion = new SecIngestionService(jdbc, mock(SecEdgarAdapter.class),
                mock(IngestionAuditService.class), new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-07T14:25:00Z"), ZoneOffset.UTC),
                mock(ProviderConflictService.class), mock(SecFinancialMetricService.class));
        var companyFacts = new ObjectMapper().readTree("""
                {"facts":{"us-gaap":{"Revenues":{"label":"Revenue","units":{"USD":[
                  {"accn":"0000320193-26-000001","form":"10-Q","filed":"2026-11-02",
                   "start":"2026-07-01","end":"2026-09-30","fy":2026,"fp":"Q3","frame":"CY2026Q3","val":123456}
                ]}}}}}
                """);

        assertThat(ingestion.storeCompanyFacts(1, "0000320193", companyFacts)).isEqualTo(1);
        assertThat(ingestion.storeCompanyFacts(1, "0000320193", companyFacts)).isZero();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object[]>> batch = ArgumentCaptor.forClass(List.class);
        verify(jdbc, times(2)).batchUpdate(sql.capture(), batch.capture());
        assertThat(sql.getAllValues()).allSatisfy(statement -> assertThat(statement).contains("ON CONFLICT(source_record_id) DO NOTHING"));
        Object[] fact = capturedFacts.getFirst();
        assertThat(fact[0]).isEqualTo(1L);
        assertThat(fact[3]).isEqualTo("us-gaap");
        assertThat(fact[4]).isEqualTo("Revenues");
        assertThat(fact[13]).isEqualTo(new BigDecimal("123456"));
        assertThat(fact[14].toString()).contains("\"accn\":\"0000320193-26-000001\"");
    }
}