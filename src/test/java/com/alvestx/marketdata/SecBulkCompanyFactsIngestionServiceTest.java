package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alvestx.marketdata.SecBulkCompanyFactsIngestionService.ProcessStats;
import com.alvestx.marketdata.SecBulkCompanyFactsIngestionService.RunJob;
import com.alvestx.marketdata.SecCompanyUniverseService.CompanyRef;
import com.alvestx.marketdata.provider.ProviderHttp;
import com.alvestx.marketdata.provider.SecEdgarAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.TaskScheduler;

class SecBulkCompanyFactsIngestionServiceTest {
    @Test
    void queuesInitialBulkImportWhenNoSuccessfulJobExists() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false);
        TaskScheduler taskScheduler = mock(TaskScheduler.class);
        when(taskScheduler.schedule(any(Runnable.class), any(Instant.class))).thenReturn(mock(ScheduledFuture.class));
        SecBulkCompanyFactsIngestionService service = new SecBulkCompanyFactsIngestionService(jdbc,
                mock(SecEdgarAdapter.class), mock(SecCompanyUniverseService.class), mock(SecIngestionService.class),
                mock(SecFinancialMetricService.class), mock(IngestionAuditService.class), new ObjectMapper(),
                taskScheduler, Clock.systemUTC(), 25, Duration.ofMinutes(5));

        service.runInitialImportWhenNeeded();

        verify(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
    }

    @Test
    void doesNotQueueInitialBulkImportAfterACompletedJob() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        TaskScheduler taskScheduler = mock(TaskScheduler.class);
        SecBulkCompanyFactsIngestionService service = new SecBulkCompanyFactsIngestionService(jdbc,
                mock(SecEdgarAdapter.class), mock(SecCompanyUniverseService.class), mock(SecIngestionService.class),
                mock(SecFinancialMetricService.class), mock(IngestionAuditService.class), new ObjectMapper(),
                taskScheduler, Clock.systemUTC(), 25, Duration.ofMinutes(5));

        service.runInitialImportWhenNeeded();

        verifyNoInteractions(taskScheduler);
    }

    @Test
    void skipsInitialImportCheckWhenDatabaseSchemaIsUnavailable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenThrow(
                new BadSqlGrammarException("initial SEC import probe", "SELECT", new SQLException("table missing")));
        TaskScheduler taskScheduler = mock(TaskScheduler.class);
        SecBulkCompanyFactsIngestionService service = new SecBulkCompanyFactsIngestionService(jdbc,
                mock(SecEdgarAdapter.class), mock(SecCompanyUniverseService.class), mock(SecIngestionService.class),
                mock(SecFinancialMetricService.class), mock(IngestionAuditService.class), new ObjectMapper(),
                taskScheduler, Clock.systemUTC(), 25, Duration.ofMinutes(5));

        assertThatCode(service::runInitialImportWhenNeeded).doesNotThrowAnyException();
        verifyNoInteractions(taskScheduler);
    }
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
                Clock.systemUTC(), 25, Duration.ofMinutes(5));
        HttpHeaders headers = new HttpHeaders();
        headers.set("ETag", "\"archive-1\"");
        ProviderHttp.StreamBody body = new ProviderHttp.StreamBody(zip(), headers);

        ProcessStats result = service.processArchive(body.inputStream(), headers.getETag(), headers.getFirst("Last-Modified"),
                new RunJob(1, null, null, "RUNNING", false, null, null),
                Map.of("0000000001", new CompanyRef(7, "0000000001", "Example Corp", "DISCOVERED")),
                java.util.UUID.randomUUID());

        assertThat(result.companiesProcessed()).isEqualTo(1);
        assertThat(result.factsInserted()).isEqualTo(4);
        assertThat(result.failures()).isZero();
        verify(rawFacts).storeCompanyFacts(eq(7L), eq("0000000001"), any(JsonNode.class));
        verify(metrics).refresh(7);
    }

    @Test
    void retriesAnIncompleteJobAfterAnExistingWorkerLeaseMayExpire() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(java.util.List.of());
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        TaskScheduler taskScheduler = mock(TaskScheduler.class);
        when(taskScheduler.schedule(any(Runnable.class), any(Instant.class))).thenReturn(mock(ScheduledFuture.class));
        Clock clock = Clock.fixed(Instant.parse("2026-12-11T13:50:00Z"), java.time.ZoneOffset.UTC);
        SecBulkCompanyFactsIngestionService service = new SecBulkCompanyFactsIngestionService(jdbc,
                mock(SecEdgarAdapter.class), mock(SecCompanyUniverseService.class), mock(SecIngestionService.class),
                mock(SecFinancialMetricService.class), mock(IngestionAuditService.class), new ObjectMapper(),
                taskScheduler, clock, 25, Duration.ofMinutes(5));

        service.execute();

        verify(taskScheduler).schedule(any(Runnable.class), eq(clock.instant().plus(Duration.ofMinutes(5))));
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