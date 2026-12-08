package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class SecFinancialMetricServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final List<Object[]> stored = new ArrayList<>();
    private List<FactFixture> facts;

    @BeforeEach
    void setUp() throws Exception {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(1);
            List<Object> mapped = new ArrayList<>();
            for (int i = 0; i < facts.size(); i++) mapped.add(mapper.mapRow(resultSet(facts.get(i)), i));
            return mapped;
        });
        when(jdbc.batchUpdate(anyString(), any(List.class))).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<Object[]> batch = invocation.getArgument(1);
            stored.addAll(batch);
            int[] counts = new int[batch.size()];
            Arrays.fill(counts, 1);
            return counts;
        });
    }

    @Test
    void mapsConfiguredTagsAndDerivesStandaloneQuartersAndTtm() {
        SecFinancialMetricMappings mappings = mappings(Map.of(
                "income_revenue", "us-gaap:Revenues,us-gaap:SalesRevenueNet",
                "cashflow_operating_cash_flow", "us-gaap:NetCashProvidedByUsedInOperatingActivities",
                "cashflow_capital_expenditures", "us-gaap:PaymentsToAcquirePropertyPlantAndEquipment"));
        facts = new ArrayList<>();
        addFiscalFacts("Revenues", "income", List.of("100", "230", "390", "600"));
        addFiscalFacts("NetCashProvidedByUsedInOperatingActivities", "cashflow", List.of("80", "180", "300", "450"));
        addFiscalFacts("PaymentsToAcquirePropertyPlantAndEquipment", "cashflow", List.of("10", "30", "50", "80"));

        new SecFinancialMetricService(jdbc, mappings, new ObjectMapper()).refresh(1);

        assertThat(value("income.revenue", "QUARTERLY", "2024-06-30")).isEqualByComparingTo("130");
        assertThat(value("income.revenue", "QUARTERLY", "2024-09-30")).isEqualByComparingTo("160");
        assertThat(value("income.revenue", "QUARTERLY", "2024-12-31")).isEqualByComparingTo("210");
        assertThat(value("income.revenue", "ANNUAL", "2024-12-31")).isEqualByComparingTo("600");
        assertThat(value("income.revenue", "TTM", "2024-12-31")).isEqualByComparingTo("600");
        assertThat(row("income.revenue", "QUARTERLY", "2024-12-31")[12]).isEqualTo("Q4");
        assertThat(row("income.revenue", "TTM", "2024-12-31")[12]).isEqualTo("TTM");
        assertThat(value("cashflow.free_cash_flow", "TTM", "2024-12-31")).isEqualByComparingTo("370");
        assertThat(row("cashflow.free_cash_flow", "TTM", "2024-12-31")[22].toString())
                .isEqualTo("Sum of the latest four standalone quarters");
    }

    @Test
    void rejectsWrongUnitsAndDurationFactsForInstantMetrics() {
        SecFinancialMetricMappings mappings = mappings(Map.of(
                "income_revenue", "us-gaap:Revenues",
                "balance_cash_and_cash_equivalents", "us-gaap:CashAndCashEquivalentsAtCarryingValue"));
        facts = List.of(
                fact("rev-shares", "us-gaap", "Revenues", "shares", "2024-01-01", "2024-03-31", "10-Q", "100"),
                fact("cash-instant", "us-gaap", "CashAndCashEquivalentsAtCarryingValue", "USD", null, "2024-03-31", "10-Q", "500"),
                fact("cash-duration", "us-gaap", "CashAndCashEquivalentsAtCarryingValue", "USD", "2024-01-01", "2024-03-31", "10-Q", "600"));

        new SecFinancialMetricService(jdbc, mappings, new ObjectMapper()).refresh(1);

        assertThat(stored).hasSize(1);
        assertThat(stored.getFirst()[2]).isEqualTo("balance.cash_and_cash_equivalents");
        assertThat(stored.getFirst()[10]).isEqualTo("INSTANT");
        assertThat(stored.getFirst()[4]).isEqualTo(new BigDecimal("500"));
    }

    @Test
    void marksDisagreeingAlternativeConceptsInsteadOfSelectingOne() {
        SecFinancialMetricMappings mappings = mappings(Map.of("income_revenue", "us-gaap:Revenues,us-gaap:SalesRevenueNet"));
        facts = List.of(
                fact("revenue-a", "us-gaap", "Revenues", "USD", "2024-01-01", "2024-03-31", "10-Q", "100"),
                fact("revenue-b", "us-gaap", "SalesRevenueNet", "USD", "2024-01-01", "2024-03-31", "10-Q", "105"));

        new SecFinancialMetricService(jdbc, mappings, new ObjectMapper()).refresh(1);

        assertThat(stored).hasSize(2);
        assertThat(stored).allSatisfy(row -> {
            assertThat(row[2]).isEqualTo("income.revenue");
            assertThat(row[24]).isEqualTo("CONFLICTING_MAPPING");
        });
    }

    private BigDecimal value(String metric, String periodType, String end) {
        return (BigDecimal) row(metric, periodType, end)[4];
    }

    private Object[] row(String metric, String periodType, String end) {
        return stored.stream().filter(row -> row[2].equals(metric) && row[10].equals(periodType) && row[8].toString().equals(end))
                .findFirst().orElseThrow(() -> new AssertionError("Missing " + metric + " " + periodType + " " + end));
    }

    private void addFiscalFacts(String concept, String statement, List<String> values) {
        String key = concept;
        facts.add(fact(statement + "-q1-" + key, "us-gaap", concept, "USD", "2024-01-01", "2024-03-31", "10-Q", values.get(0)));
        facts.add(fact(statement + "-q2-" + key, "us-gaap", concept, "USD", "2024-01-01", "2024-06-30", "10-Q", values.get(1)));
        facts.add(fact(statement + "-q3-" + key, "us-gaap", concept, "USD", "2024-01-01", "2024-09-30", "10-Q", values.get(2)));
        facts.add(fact(statement + "-fy-" + key, "us-gaap", concept, "USD", "2024-01-01", "2024-12-31", "10-K", values.get(3)));
    }

    private static FactFixture fact(String id, String taxonomy, String concept, String unit,
            String start, String end, String form, String value) {
        String period = start == null ? "FY" : end.substring(5, 7).equals("03") ? "Q1" :
                end.substring(5, 7).equals("06") ? "Q2" : end.substring(5, 7).equals("09") ? "Q3" : "FY";
        return new FactFixture(id, taxonomy, concept, unit, start, end, form, period,
                form.startsWith("10-K") ? "2025-02-15" : end.substring(0, 4) + (period.equals("Q1") ? "-05-01" : period.equals("Q2") ? "-08-01" : "-11-01"),
                "0000000001-24-000001", value);
    }

    private static SecFinancialMetricMappings mappings(Map<String, String> concepts) {
        SecFinancialMetricMappings mappings = new SecFinancialMetricMappings();
        mappings.setConcepts(concepts);
        return mappings;
    }

    private static java.sql.ResultSet resultSet(FactFixture fact) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("source_record_id")).thenReturn(fact.id());
        when(rs.getString("taxonomy")).thenReturn(fact.taxonomy());
        when(rs.getString("concept")).thenReturn(fact.concept());
        when(rs.getString("unit")).thenReturn(fact.unit());
        when(rs.getDate("period_start")).thenReturn(fact.start() == null ? null : Date.valueOf(fact.start()));
        when(rs.getDate("reporting_period_end")).thenReturn(Date.valueOf(fact.end()));
        when(rs.getObject("fiscal_year", Integer.class)).thenReturn(2024);
        when(rs.getString("fiscal_period")).thenReturn(fact.fiscalPeriod());
        when(rs.getString("form_type")).thenReturn(fact.form());
        when(rs.getDate("publication_date")).thenReturn(Date.valueOf(fact.filed()));
        when(rs.getDate("filed_at")).thenReturn(Date.valueOf(fact.filed()));
        when(rs.getBigDecimal("value")).thenReturn(new BigDecimal(fact.value()));
        when(rs.getString("currency")).thenReturn("USD");
        when(rs.getString("accession_number")).thenReturn(fact.accession());
        when(rs.getString("filing_url")).thenReturn("https://www.sec.gov/Archives/edgar/data/1/" + fact.accession() + "/");
        when(rs.getString("sec_cik")).thenReturn("0000000001");
        when(rs.getString("raw_payload")).thenReturn("{\"frame\":\"CY2024Q1\"}");
        return rs;
    }

    private record FactFixture(String id, String taxonomy, String concept, String unit, String start,
            String end, String form, String fiscalPeriod, String filed, String accession, String value) { }
}