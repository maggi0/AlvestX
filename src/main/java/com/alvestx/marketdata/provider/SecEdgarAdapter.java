package com.alvestx.marketdata.provider;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SecEdgarAdapter {
    private static final String PROVIDER = "SEC_EDGAR";
    private static final String DEFAULT_LEGACY_DIRECTORY_URL = "https://www.sec.gov/files/company_tickers.json";
    private static final String DEFAULT_COMPANY_FACTS_ARCHIVE_URL = "https://www.sec.gov/Archives/edgar/daily-index/xbrl/companyfacts.zip";
    private final ProviderHttp http;
    private final String baseUrl;
    private final String directoryUrl;
    private final String legacyDirectoryUrl;
    private final String companyFactsArchiveUrl;

    @Autowired
    public SecEdgarAdapter(ProviderHttp http,
            @Value("${providers.sec.data-base-url:https://data.sec.gov}") String baseUrl,
            @Value("${providers.sec.directory-url:https://www.sec.gov/files/company_tickers_exchange.json}") String directoryUrl,
            @Value("${providers.sec.legacy-ticker-url:https://www.sec.gov/files/company_tickers.json}") String legacyDirectoryUrl,
            @Value("${providers.sec.company-facts-archive-url:https://www.sec.gov/Archives/edgar/daily-index/xbrl/companyfacts.zip}") String companyFactsArchiveUrl) {
        this.http = http;
        this.baseUrl = baseUrl;
        this.directoryUrl = directoryUrl;
        this.legacyDirectoryUrl = legacyDirectoryUrl;
        this.companyFactsArchiveUrl = companyFactsArchiveUrl;
    }

    public SecEdgarAdapter(ProviderHttp http, String baseUrl, String directoryUrl) {
        this(http, baseUrl, directoryUrl, DEFAULT_LEGACY_DIRECTORY_URL, DEFAULT_COMPANY_FACTS_ARCHIVE_URL);
    }

    public List<SecCompanyRecord> companyDirectory() {
        JsonNode rows = http.get(PROVIDER, directoryUrl, "/files/company_tickers_exchange.json", Map.of());
        return parseCompanyDirectory(rows, false);
    }

    public List<SecCompanyRecord> marketWideCompanyDirectory() {
        List<SecCompanyRecord> records = new ArrayList<>(companyDirectory());
        JsonNode legacy = http.get(PROVIDER, legacyDirectoryUrl, "/files/company_tickers.json", Map.of());
        List<SecCompanyRecord> legacyRows = parseCompanyDirectory(legacy, true);
        java.util.Set<String> mapped = records.stream().map(row -> row.cik() + "|" + row.ticker()).collect(java.util.stream.Collectors.toSet());
        for (SecCompanyRecord row : legacyRows) {
            if (mapped.add(row.cik() + "|" + row.ticker())) records.add(row);
        }
        return records.stream().collect(java.util.stream.Collectors.toMap(
                row -> row.cik() + "|" + row.ticker() + "|" + row.exchange(), row -> row, (left, right) -> left,
                java.util.LinkedHashMap::new)).values().stream().toList();
    }

    private static List<SecCompanyRecord> parseCompanyDirectory(JsonNode rows, boolean legacy) {
        List<SecCompanyRecord> companies = new ArrayList<>();
        if (rows.isArray()) {
            rows.forEach(row -> addCompany(companies, row.path("cik"), row.path("name"),
                    row.path("ticker"), legacy ? com.fasterxml.jackson.databind.node.TextNode.valueOf("UNKNOWN") : row.path("exchange")));
        } else if (rows.has("data") && rows.path("fields").isArray()) {
            JsonNode fields = rows.path("fields");
            JsonNode data = rows.path("data");
            int cikIndex = fieldIndex(fields, legacy ? "cik_str" : "cik");
            int nameIndex = fieldIndex(fields, legacy ? "title" : "name");
            int tickerIndex = fieldIndex(fields, "ticker");
            int exchangeIndex = fieldIndex(fields, "exchange");
            if (legacy && exchangeIndex < 0) exchangeIndex = -1;
            if (data.isArray() && cikIndex >= 0 && nameIndex >= 0 && tickerIndex >= 0) {
                int resolvedExchangeIndex = exchangeIndex;
                data.forEach(row -> addCompany(companies, at(row, cikIndex), at(row, nameIndex),
                        at(row, tickerIndex), legacy || resolvedExchangeIndex < 0
                                ? com.fasterxml.jackson.databind.node.TextNode.valueOf("UNKNOWN") : at(row, resolvedExchangeIndex)));
            }
        } else {
            rows.fields().forEachRemaining(entry -> {
                JsonNode row = entry.getValue();
                JsonNode cik = row.has("cik_str") ? row.path("cik_str") : row.path("cik");
                JsonNode name = row.has("title") ? row.path("title") : row.path("name");
                addCompany(companies, cik, name, row.path("ticker"),
                        legacy ? com.fasterxml.jackson.databind.node.TextNode.valueOf("UNKNOWN") : row.path("exchange"));
            });
        }
        return companies;
    }

    public <T> ProviderHttp.StreamResult<T> downloadCompanyFactsArchive(Map<String, String> headers,
            java.util.function.Function<ProviderHttp.StreamBody, T> processor) {
        return http.getStream(PROVIDER, companyFactsArchiveUrl,
                "/Archives/edgar/daily-index/xbrl/companyfacts.zip", headers, processor);
    }

    public String companyFactsArchiveUrl() { return companyFactsArchiveUrl; }

    private static void addCompany(List<SecCompanyRecord> companies, JsonNode cikNode, JsonNode nameNode,
            JsonNode tickerNode, JsonNode exchangeNode) {
        String cik = cikNode.asText("").trim();
        String ticker = tickerNode.asText("").trim();
        if (ticker.isBlank() || cik.isBlank()) return;
        try {
            companies.add(new SecCompanyRecord(ticker.toUpperCase(java.util.Locale.ROOT), exchangeNode.asText("").trim(),
                    String.format(java.util.Locale.ROOT, "%010d", Long.parseLong(cik)), nameNode.asText("").trim()));
        } catch (NumberFormatException ignored) {
            // Ignore malformed rows while retaining valid SEC directory entries.
        }
    }

    private static int fieldIndex(JsonNode fields, String name) {
        if (!fields.isArray()) return -1;
        for (int i = 0; i < fields.size(); i++) if (name.equals(fields.get(i).asText())) return i;
        return -1;
    }

    private static JsonNode at(JsonNode row, int index) {
        return row.isArray() && index < row.size() ? row.get(index) : com.fasterxml.jackson.databind.node.NullNode.getInstance();
    }

    public List<SecFilingRecord> recentFilings(String cik) {
        String digits = cik.replaceFirst("^0+(?!$)", "");
        String url = baseUrl + "/submissions/CIK" + cik + ".json";
        JsonNode root = http.get(PROVIDER, url, "/submissions/CIK" + cik + ".json", Map.of());
        JsonNode recent = root.path("filings").path("recent");
        JsonNode forms = recent.path("form");
        List<SecFilingRecord> result = new ArrayList<>();
        for (int i = 0; i < forms.size(); i++) {
            String accession = at(recent, "accessionNumber", i);
            String form = at(recent, "form", i);
            String filed = at(recent, "filingDate", i);
            if (accession.isBlank() || filed.isBlank()) continue;
            String primary = at(recent, "primaryDocument", i);
            String reportDate = at(recent, "reportDate", i);
            String archiveUrl = "https://www.sec.gov/Archives/edgar/data/" + digits + "/" + accession.replace("-", "") + "/" + primary;
            result.add(new SecFilingRecord(accession, form, filed, reportDate, primary, archiveUrl, recentRow(recent, i).toString()));
        }
        return result;
    }

    public JsonNode companyFacts(String cik) {
        String url = baseUrl + "/api/xbrl/companyfacts/CIK" + cik + ".json";
        return http.get(PROVIDER, url, "/api/xbrl/companyfacts/CIK" + cik + ".json", Map.of());
    }

    public String filingDocument(String url) {
        return http.getText(PROVIDER, url, "/Archives/edgar/data/{cik}/{accession}/{document}");
    }

    public List<String> filingXmlDocuments(SecFilingRecord filing) {
        String marker = filing.accession().replace("-", "") + "/";
        int markerIndex = filing.url().indexOf(marker);
        if (markerIndex < 0) return filing.primaryDocument() != null && filing.primaryDocument().endsWith(".xml") ? List.of(filing.url()) : List.of();
        String archiveBase = filing.url().substring(0, markerIndex + marker.length());
        JsonNode index = http.get(PROVIDER, archiveBase + "index.json", "/Archives/edgar/data/{cik}/{accession}/index.json", Map.of());
        List<String> documents = new ArrayList<>();
        JsonNode items = index.path("directory").path("item");
        if (items.isArray()) for (JsonNode item : items) {
            String name = item.path("name").asText("");
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            if (lower.endsWith(".xml") && !lower.endsWith(".xsd") && !lower.contains("_cal") &&
                    !lower.contains("_def") && !lower.contains("_lab") && !lower.contains("_pre")) documents.add(archiveBase + name);
        }
        if (documents.isEmpty() && filing.primaryDocument() != null && filing.primaryDocument().endsWith(".xml")) documents.add(filing.url());
        return documents;
    }

    private static JsonNode recentRow(JsonNode recent, int index) {
        com.fasterxml.jackson.databind.node.ObjectNode row = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        recent.fields().forEachRemaining(field -> {
            JsonNode values = field.getValue();
            if (values.isArray() && index < values.size()) row.set(field.getKey(), values.get(index));
        });
        return row;
    }

    private static String text(JsonNode node, String field) { return node.path(field).asText("").trim(); }
    private static String at(JsonNode row, String field, int index) {
        JsonNode values = row.path(field);
        return values.isArray() && index < values.size() ? values.get(index).asText("") : "";
    }

    public record SecCompanyRecord(String ticker, String exchange, String cik, String name) { }
    public record SecFilingRecord(String accession, String form, String filed, String reportDate,
            String primaryDocument, String url, String rawPayload) { }
}
