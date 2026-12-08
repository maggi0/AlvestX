package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.alvestx.marketdata.provider.SecEdgarAdapter;
import com.alvestx.marketdata.provider.SecEdgarAdapter.SecCompanyRecord;
import java.sql.ResultSet;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class SecCompanyUniverseServiceTest {
    @Test
    void deduplicatesCompaniesByCikButPreservesSeparateTickerListings() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SecEdgarAdapter sec = mock(SecEdgarAdapter.class);
        when(sec.marketWideCompanyDirectory()).thenReturn(List.of(
                new SecCompanyRecord("320193", "Apple Inc.", "AAPL", "Nasdaq"),
                new SecCompanyRecord("320193", "Apple Inc.", "AAPL.A", "Nasdaq"),
                new SecCompanyRecord("789019", "Microsoft Corporation", "MSFT", "Nasdaq")));
        when(jdbc.batchUpdate(anyString(), any(List.class))).thenAnswer(invocation -> {
            List<?> batch = invocation.getArgument(1);
            int[] counts = new int[batch.size()];
            Arrays.fill(counts, 1);
            return counts;
        });
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(1);
            return List.of(companyResultSet(10, "0000320193").map(mapper, 0), companyResultSet(20, "0000789019").map(mapper, 1));
        });
        SecCompanyUniverseService service = new SecCompanyUniverseService(jdbc, sec, Clock.systemUTC(), 1);

        SecCompanyUniverseService.UniverseRefreshResult result = service.refresh();

        assertThat(result.companies()).isEqualTo(2);
        assertThat(result.securities()).isEqualTo(3);
        assertThat(result.mappingConflicts()).isZero();
    }

    private static ResultSetFixture companyResultSet(long id, String cik) {
        return new ResultSetFixture(id, cik);
    }

    private record ResultSetFixture(long id, String cik) {
        private Object map(RowMapper<Object> mapper, int row) throws Exception {
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(id);
            when(rs.getString("sec_cik")).thenReturn(cik);
            return mapper.mapRow(rs, row);
        }
    }
}