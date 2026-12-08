package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alvestx.marketdata.SecBulkCompanyFactsIngestionService.ProcessStats;
import com.alvestx.marketdata.SecBulkCompanyFactsIngestionService.RunJob;
import com.alvestx.marketdata.SecCompanyUniverseService.CompanyRef;
import com.alvestx.marketdata.provider.ProviderHttp;
import com.alvestx.marketdata.provider.SecEdgarAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.TaskScheduler;

class SecBulkCompanyFactsIngestionServiceTest {
    @Test
    void streamsAndProcessesACompanyFactsZipEntryByCik() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(java.util.List.of());
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(1);
        SecEdgarAdapter sec = mock(SecEdgarAdapter.class);
        SecCompanyUniverseService universe = mock(SecCompanyUniverseService.class);
        SecIngestionService rawFacts = mock(SecIngestionService.class);
        SecFinancialMetricService metrics = mock(SecFinancialMetricService.class);
        when(rawFacts.storeCompanyFacts(eq(7L), eq("0000000001"), any(JsonNode.class))).thenReturn(4);
        SecBulkCompanyFactsIngestionService service = new SecBulkCompanyFactsIngestionService(jdbc, sec, universe,
                rawFacts, metrics, mock(IngestionAuditService.class), new ObjectMapper(), mock(TaskScheduler.class),
                Clock.systemUTC(), 25);
        HttpHeaders headers = new HttpHeaders();
        headers.set("ETag", "\"archive-1\"");
        ProviderHttp.StreamBody body = new ProviderHttp.StreamBody(zip(), headers);

        ProcessStats result = service.processArchive(body,
                new RunJob(1, null, null, "RUNNING", false, null, null),
                Map.of("0000000001", new CompanyRef(7, "0000000001", "Example Corp", "DISCOVERED")),
                java.util.UUID.randomUUID());

        assertThat(result.companiesProcessed()).isEqualTo(1);
        assertThat(result.factsInserted()).isEqualTo(4);
        assertThat(result.failures()).isZero();
        verify(rawFacts).storeCompanyFacts(eq(7L), eq("0000000001"), any(JsonNode.class));
        verify(metrics).refresh(7);
    }

    private static java.io.InputStream zip() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream output = new ZipOutputStream(bytes)) {
            output.putNextEntry(new ZipEntry("CIK0000000001.json"));
            output.write("{\"facts\":{}}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            output.closeEntry();
        }
        return new java.io.ByteArrayInputStream(bytes.toByteArray());
    }
}