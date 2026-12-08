package com.alvestx.marketdata;

import com.alvestx.fundamentals.ProviderConflictService;
import com.alvestx.marketdata.provider.SecEdgarAdapter;
import com.alvestx.marketdata.provider.SecEdgarAdapter.SecFilingRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.StringReader;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

@Service
public class SecIngestionService {
    private static final java.util.Set<String> XBRL_FORMS = java.util.Set.of("10-K", "10-K/A", "10-Q", "10-Q/A",
            "8-K", "8-K/A", "20-F", "20-F/A", "40-F", "40-F/A", "6-K", "6-K/A");
    private final JdbcTemplate jdbc;
    private final SecEdgarAdapter sec;
    private final IngestionAuditService audit;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ProviderConflictService conflicts;
    private final SecFinancialMetricService financialMetrics;

    public SecIngestionService(JdbcTemplate jdbc, SecEdgarAdapter sec, IngestionAuditService audit,
            ObjectMapper objectMapper, Clock clock, ProviderConflictService conflicts, SecFinancialMetricService financialMetrics) {
        this.jdbc = jdbc; this.sec = sec; this.audit = audit; this.objectMapper = objectMapper;
        this.clock = clock; this.conflicts = conflicts; this.financialMetrics = financialMetrics;
    }

    public void pollWatchlist() {
        long run = audit.start("SEC_EDGAR", "sec-submissions-and-xbrl");
        List<WatchedCompany> companies = jdbc.query("""
                SELECT DISTINCT c.id, c.sec_cik FROM watchlist_items w JOIN securities s ON s.id = w.security_id
                JOIN companies c ON c.id = s.company_id WHERE w.active = TRUE AND s.is_active = TRUE ORDER BY c.sec_cik
                """, (rs, row) -> new WatchedCompany(rs.getLong("id"), rs.getString("sec_cik").trim()));
        int checked = 0, inserted = 0;
        List<String> errors = new ArrayList<>();
        for (WatchedCompany company : companies) {
            checked++;
            try { inserted += ingestCompany(company); }
            catch (Exception e) { errors.add(company.cik() + ": " + safeMessage(e)); }
        }
        audit.finish(run, resultStatus(checked, errors), checked, inserted, String.join("\n", errors));
    }

    int ingestCompany(WatchedCompany company) {
        List<SecFilingRecord> recent = sec.recentFilings(company.cik());
        int inserted = 0;
        boolean refreshFacts = false;
        for (SecFilingRecord filing : recent) {
            if (!isSupportedFiling(filing.form())) continue;
            int created = jdbc.update("""
                    INSERT INTO sec_filings(company_id, provider, accession_number, form_type, filed_at,
                        reporting_period_end, primary_document, filing_url, raw_payload)
                    VALUES (?, 'SEC_EDGAR', ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) ON CONFLICT(accession_number) DO NOTHING
                    """, company.id(), filing.accession(), filing.form(), Date.valueOf(LocalDate.parse(filing.filed())),
                    sqlDate(filing.reportDate()), filing.primaryDocument(), filing.url(), filing.rawPayload());
            if (created == 0 && (!filing.form().startsWith("13F-HR") || has13fObservations(filing.accession()))) continue;
            if (created > 0) inserted++;
            long filingId = jdbc.queryForObject("SELECT id FROM sec_filings WHERE accession_number = ?", Long.class, filing.accession());
            if (filing.form().startsWith("4")) {
                try { for (String documentUrl : sec.filingXmlDocuments(filing)) parseForm4(filingId, filing, documentUrl, sec.filingDocument(documentUrl)); }
                catch (Exception e) { throw new IllegalStateException("Could not parse Form 4 " + filing.accession(), e); }
            }
            if (filing.form().startsWith("13F-HR")) {
                try { for (String documentUrl : sec.filingXmlDocuments(filing)) parse13f(filing, company.cik(), documentUrl, sec.filingDocument(documentUrl)); }
                catch (Exception e) { throw new IllegalStateException("Could not parse Form 13F " + filing.accession(), e); }
            }
            refreshFacts |= XBRL_FORMS.contains(filing.form());
        }
        if (refreshFacts) {
            inserted += ingestCompanyFacts(company);
            conflicts.detectCompanyConflicts(company.id());
        }
        if (refreshFacts || !financialMetrics.hasNormalizedMetrics(company.id())) financialMetrics.refresh(company.id());
        return inserted;
    }

    private boolean has13fObservations(String accession) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM institutional_ownership_observations WHERE source_filing_accession = ?
                """, Integer.class, accession);
        return count != null && count > 0;
    }

    private int ingestCompanyFacts(WatchedCompany company) {
        JsonNode root = sec.companyFacts(company.cik());
        return storeCompanyFacts(company.id(), company.cik(), root, true);
    }

    public int storeCompanyFacts(long companyId, String cik, JsonNode root) {
        return storeCompanyFacts(companyId, cik, root, false);
    }

    private int storeCompanyFacts(long companyId, String cik, JsonNode root, boolean loadFilingIds) {
        JsonNode taxonomies = root.path("facts");
        LocalDate cutoff = LocalDate.now(clock).minusYears(8);
        int inserted = 0;
        Map<String, Long> filingIds = new HashMap<>();
        if (loadFilingIds) jdbc.query("SELECT accession_number, id FROM sec_filings WHERE company_id = ?",
                (rs, row) -> Map.entry(rs.getString(1), rs.getLong(2)), companyId)
                .forEach(filing -> filingIds.put(filing.getKey(), filing.getValue()));
        List<Object[]> batch = new ArrayList<>(500);
        var taxonomyIterator = taxonomies.fields();
        while (taxonomyIterator.hasNext()) {
            var taxonomy = taxonomyIterator.next();
            var conceptIterator = taxonomy.getValue().fields();
            while (conceptIterator.hasNext()) {
                var concept = conceptIterator.next();
                JsonNode units = concept.getValue().path("units");
                var unitIterator = units.fields();
                while (unitIterator.hasNext()) {
                    var unit = unitIterator.next();
                    for (JsonNode fact : unit.getValue()) {
                        String filed = fact.path("filed").asText("");
                        String end = fact.path("end").asText("");
                        String accn = fact.path("accn").asText("");
                        if (filed.isBlank() || end.isBlank() || accn.isBlank()) continue;
                        LocalDate filedDate = LocalDate.parse(filed);
                        LocalDate endDate = LocalDate.parse(end);
                        String form = fact.path("form").asText("");
                        if (filedDate.isBefore(cutoff) || endDate.isBefore(cutoff) || !isFinancialForm(form)) continue;
                        String start = fact.path("start").asText("");
                        String fy = fact.path("fy").asText("");
                        String fp = fact.path("fp").asText("");
                        String frame = fact.path("frame").asText("");
                        String value = fact.path("val").asText("");
                        String currency = currencyFromUnit(unit.getKey());
                        String sourceId = String.join("|", cik, taxonomy.getKey(), concept.getKey(), unit.getKey(),
                                accn, start, end, fy, fp, frame, value);
                        Long filingId = filingIds.get(accn);
                        batch.add(new Object[]{
                                companyId, filingId, sourceId, taxonomy.getKey(), concept.getKey(), unit.getKey(),
                                Date.valueOf(endDate), sqlDate(start), Date.valueOf(endDate), integerOrNull(fy), emptyToNull(fp),
                                emptyToNull(form), Date.valueOf(filedDate), new BigDecimal(value), fact.toString(), currency
                        });
                        if (batch.size() >= 500) inserted += insertFactBatch(batch);
                    }
                }
            }
        }
        if (!batch.isEmpty()) inserted += insertFactBatch(batch);
        return inserted;
    }

    private int insertFactBatch(List<Object[]> rows) {
        int[] counts = jdbc.batchUpdate("""
                INSERT INTO sec_xbrl_facts(company_id, filing_id, provider, source_record_id, taxonomy, concept, unit,
                    observation_date, period_start, reporting_period_end, fiscal_year, fiscal_period, form_type,
                    publication_date, value, raw_payload, currency)
                VALUES (?, ?, 'SEC_EDGAR', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                ON CONFLICT(source_record_id) DO NOTHING
                """, rows);
        rows.clear();
        int inserted = 0;
        for (int count : counts) if (count > 0) inserted += count;
        return inserted;
    }

    private void parseForm4(long filingId, SecFilingRecord filing, String documentUrl, String xml) throws Exception {
        org.w3c.dom.Document document = parseXml(xml);
        String ownerCik = firstText(document, "rptOwnerCik");
        String ownerName = firstText(document, "rptOwnerName");
        NodeList transactions = document.getElementsByTagNameNS("*", "nonDerivativeTransaction");
        for (int i = 0; i < transactions.getLength(); i++) {
            Node transaction = transactions.item(i);
            String date = childValue(transaction, "transactionDate");
            String security = childValue(transaction, "securityTitle");
            String code = childValue(transaction, "transactionCode");
            String shares = childValue(transaction, "transactionShares");
            String price = childValue(transaction, "transactionPricePerShare");
            String after = childValue(transaction, "sharesOwnedFollowingTransaction");
            String acquired = childValue(transaction, "transactionAcquiredDisposedCode");
            String sourceId = filing.accession() + "|nonDerivative|" + documentName(documentUrl) + "|" + i;
            ObjectNode raw = objectMapper.createObjectNode().put("transactionDate", date).put("securityTitle", security)
                    .put("transactionCode", code).put("shares", shares).put("pricePerShare", price)
                    .put("sharesOwnedAfter", after).put("acquiredDisposed", acquired);
            jdbc.update("""
                    INSERT INTO insider_transactions(filing_id, source_record_id, reporting_owner_cik, reporting_owner_name,
                        transaction_date, security_title, transaction_code, shares, price_per_share, shares_owned_after,
                        acquired_disposed, raw_payload, shares_unit)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), 'shares') ON CONFLICT(source_record_id) DO NOTHING
                    """, filingId, sourceId, padCik(ownerCik), ownerName, sqlDate(date), emptyToNull(security), emptyToNull(code),
                    decimalOrNull(shares), decimalOrNull(price), decimalOrNull(after), emptyToNull(acquired), raw.toString());
        }
    }

    private void parse13f(SecFilingRecord filing, String managerCik, String documentUrl, String xml) throws Exception {
        org.w3c.dom.Document document = parseXml(xml);
        String managerName = childOfFirst(document, "filingManager", "name");
        String report = firstText(document, "periodOfReport");
        LocalDate reportEnd = report.isBlank() ? LocalDate.parse(filing.filed()) : parseSecDate(report);
        NodeList holdings = document.getElementsByTagNameNS("*", "infoTable");
        for (int i = 0; i < holdings.getLength(); i++) {
            Node holding = holdings.item(i);
            String cusip = childValue(holding, "cusip");
            if (cusip.isBlank()) continue;
            String sourceAccession = filing.accession();
            String shares = childValue(holding, "sshPrnamt");
            String value = childValue(holding, "value");
            String sharesUnit = childValue(holding, "sshPrnamtType");
            BigDecimal reportedValueThousands = decimalOrNull(value);
            BigDecimal valueUsd = reportedValueThousands == null ? null : reportedValueThousands.movePointRight(3);
            ObjectNode raw = objectMapper.createObjectNode().put("document", documentName(documentUrl))
                    .put("reportedValue", value).put("reportedValueUnit", "USD thousands")
                    .put("shares", shares).put("sharesUnit", sharesUnit).put("holding", holding.getTextContent());
            jdbc.update("""
                    INSERT INTO institutional_ownership_observations(manager_cik, manager_name, holding_cusip, issuer_name,
                        source_filing_accession, filing_date, reporting_period_end, shares, value_usd, provider, raw_payload, shares_unit)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'SEC_EDGAR', CAST(? AS jsonb), ?)
                    ON CONFLICT(source_filing_accession, holding_cusip) DO NOTHING
                    """, padCik(managerCik), managerName, cusip, childValue(holding, "nameOfIssuer"), sourceAccession,
                    Date.valueOf(LocalDate.parse(filing.filed())), Date.valueOf(reportEnd), decimalOrNull(shares),
                    valueUsd, raw.toString(), emptyToNull(sharesUnit));
        }
    }

    private static org.w3c.dom.Document parseXml(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }

    private static String firstText(org.w3c.dom.Document doc, String localName) {
        NodeList nodes = doc.getElementsByTagNameNS("*", localName);
        return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent().trim();
    }

    private static String childOfFirst(org.w3c.dom.Document doc, String parentName, String childName) {
        NodeList parents = doc.getElementsByTagNameNS("*", parentName);
        return parents.getLength() == 0 ? "" : childValue(parents.item(0), childName);
    }

    private static String documentName(String url) {
        int slash = url.lastIndexOf('/');
        return slash < 0 ? url : url.substring(slash + 1);
    }

    private static String childValue(Node parent, String localName) {
        if (parent instanceof Element element) {
            NodeList nodes = element.getElementsByTagNameNS("*", localName);
            if (nodes.getLength() == 0) return "";
            Node node = nodes.item(0);
            if (node instanceof Element valueContainer) {
                NodeList values = valueContainer.getElementsByTagNameNS("*", "value");
                if (values.getLength() > 0) return values.item(0).getTextContent().trim();
            }
            return node.getTextContent().trim();
        }
        return "";
    }

    private static boolean isFinancialForm(String form) {
        return java.util.Set.of("10-K", "10-K/A", "10-Q", "10-Q/A", "8-K", "8-K/A",
                "20-F", "20-F/A", "40-F", "40-F/A", "6-K", "6-K/A").contains(form);
    }
    private static boolean isSupportedFiling(String form) {
        return isFinancialForm(form) || form.equals("8-K") || form.equals("8-K/A") || form.equals("4") || form.equals("4/A") ||
                form.equals("13F-HR") || form.equals("13F-HR/A") || form.equals("DEF 14A") || form.matches("DEF[A-Z0-9]*14A");
    }
    private static Date sqlDate(String value) { return value == null || value.isBlank() || value.equals("-") ? null : Date.valueOf(LocalDate.parse(value)); }
    private static LocalDate parseSecDate(String value) {
        try { return LocalDate.parse(value); }
        catch (java.time.format.DateTimeParseException ignored) {
            return LocalDate.parse(value, DateTimeFormatter.ofPattern("MM-dd-uuuu"));
        }
    }
    private static Integer integerOrNull(String value) { try { return value == null || value.isBlank() ? null : Integer.valueOf(value); } catch (NumberFormatException e) { return null; } }
    private static BigDecimal decimalOrNull(String value) { try { return value == null || value.isBlank() ? null : new BigDecimal(value); } catch (NumberFormatException e) { return null; } }
    private static String emptyToNull(String value) { return value == null || value.isBlank() ? null : value; }
    private static String padCik(String value) { try { return value == null || value.isBlank() ? null : String.format("%010d", Long.parseLong(value)); } catch (NumberFormatException e) { return null; } }
    private static String currencyFromUnit(String unit) {
        String candidate = unit.split("-per-", 2)[0];
        try { return java.util.Currency.getInstance(candidate).getCurrencyCode(); }
        catch (IllegalArgumentException e) { return null; }
    }
    private static String safeMessage(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
    private static String resultStatus(int checked, List<String> errors) { return errors.isEmpty() ? "SUCCEEDED" : checked == errors.size() ? "FAILED" : "PARTIAL"; }

    record WatchedCompany(long id, String cik) { }
}
