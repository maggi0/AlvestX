package com.alvestx.marketdata;

import com.alvestx.marketdata.ScreenerMetricRegistry.MetricDefinition;
import com.alvestx.marketdata.StockScreenerRequest.FilterNode;
import com.alvestx.marketdata.StockScreenerRequest.Sort;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ScreenerSavedScreenService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final ScreenerMetricRegistry registry;
    private final ScreenerFilterCompiler filterCompiler;

    public ScreenerSavedScreenService(JdbcTemplate jdbc, ObjectMapper objectMapper,
            ScreenerMetricRegistry registry, ScreenerFilterCompiler filterCompiler) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.registry = registry;
        this.filterCompiler = filterCompiler;
    }

    public List<SavedScreen> list() {
        return jdbc.query("""
                SELECT id, name, description, definition::text AS definition,
                       created_at, updated_at
                FROM screener_saved_screens
                ORDER BY lower(name), id
                """, savedScreenMapper());
    }

    public SavedScreen save(SaveScreenRequest request) {
        SaveScreenRequest normalized = validateAndNormalize(request);
        long id = jdbc.queryForObject("""
                INSERT INTO screener_saved_screens (name, description, definition)
                VALUES (?, ?, ?::jsonb)
                RETURNING id
                """, Long.class, normalized.name(), normalized.description(), serialize(normalized.definition()));
        return get(id);
    }

    public SavedScreen update(long id, SaveScreenRequest request) {
        SaveScreenRequest normalized = validateAndNormalize(request);
        int updated = jdbc.update("""
                UPDATE screener_saved_screens
                SET name = ?, description = ?, definition = ?::jsonb, updated_at = now()
                WHERE id = ?
                """, normalized.name(), normalized.description(), serialize(normalized.definition()), id);
        if (updated == 0) throw notFound(id);
        return get(id);
    }

    public void delete(long id) {
        if (jdbc.update("DELETE FROM screener_saved_screens WHERE id = ?", id) == 0) throw notFound(id);
    }

    private SavedScreen get(long id) {
        return jdbc.query("""
                SELECT id, name, description, definition::text AS definition,
                       created_at, updated_at
                FROM screener_saved_screens WHERE id = ?
                """, savedScreenMapper(), id).stream().findFirst().orElseThrow(() -> notFound(id));
    }

    private SaveScreenRequest validateAndNormalize(SaveScreenRequest request) {
        if (request == null || request.name() == null || request.name().isBlank()) {
            throw new IllegalArgumentException("Screen name is required");
        }
        String name = request.name().trim();
        if (name.length() > 100) throw new IllegalArgumentException("Screen name must be 100 characters or fewer");
        String description = request.description() == null || request.description().isBlank()
                ? null : request.description().trim();
        if (description != null && description.length() > 500) {
            throw new IllegalArgumentException("Screen description must be 500 characters or fewer");
        }
        ScreenDefinition definition = request.definition();
        if (definition == null) throw new IllegalArgumentException("Screen definition is required");
        if (definition.search() != null && definition.search().length() > 200) {
            throw new IllegalArgumentException("Search text must be 200 characters or fewer");
        }
        if (definition.exchanges() != null) {
            if (definition.exchanges().size() > 25) throw new IllegalArgumentException("At most 25 exchanges may be selected");
            if (definition.exchanges().stream().anyMatch(value -> value == null || value.isBlank())) {
                throw new IllegalArgumentException("Exchange filters cannot be blank");
            }
        }
        FilterNode filters = definition.filters();
        if (filters != null) filterCompiler.compile(filters);
        Sort sort = normalizeSort(definition.sort());
        List<String> columns = definition.columns() == null ? List.of() : definition.columns();
        if (columns.size() > 100) throw new IllegalArgumentException("At most 100 result columns may be selected");
        for (String column : columns) {
            if (column == null || registry.get(column) == null) {
                throw new IllegalArgumentException("Unsupported result column: " + column);
            }
        }
        if (definition.requiredMetrics() != null) {
            if (definition.requiredMetrics().size() > 30) throw new IllegalArgumentException("At most 30 required metrics may be selected");
            for (String metric : definition.requiredMetrics()) {
                MetricDefinition metricDefinition = metric == null ? null : registry.get(metric);
                if (metricDefinition == null || metricDefinition.unit().equals("text")) {
                    throw new IllegalArgumentException("Unsupported numeric metric: " + metric);
                }
            }
        }
        ScreenDefinition normalized = new ScreenDefinition(
                definition.search() == null ? null : definition.search().trim(),
                definition.exchanges() == null ? null : definition.exchanges().stream().map(String::trim).distinct().toList(),
                filters, sort, columns.stream().distinct().toList(),
                definition.requireFinancialData(), definition.requiredMetrics() == null
                        ? null : definition.requiredMetrics().stream().distinct().toList());
        return new SaveScreenRequest(name, description, normalized);
    }

    private Sort normalizeSort(Sort sort) {
        if (sort == null) return null;
        MetricDefinition definition = sort.metric() == null || sort.metric().isBlank() ? null : registry.get(sort.metric());
        if (definition == null) throw new IllegalArgumentException("Unsupported sort metric: " + sort.metric());
        String direction = sort.direction() == null ? "ASC" : sort.direction().trim().toUpperCase(java.util.Locale.ROOT);
        if (!direction.equals("ASC") && !direction.equals("DESC")) {
            throw new IllegalArgumentException("Sort direction must be ASC or DESC");
        }
        return new Sort(sort.metric(), direction);
    }

    private String serialize(ScreenDefinition definition) {
        try {
            return objectMapper.writeValueAsString(definition);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize saved screen", exception);
        }
    }

    private RowMapper<SavedScreen> savedScreenMapper() {
        return (rs, row) -> mapSavedScreen(rs);
    }

    private SavedScreen mapSavedScreen(ResultSet rs) throws SQLException {
        try {
            ScreenDefinition definition = objectMapper.readValue(rs.getString("definition"), ScreenDefinition.class);
            return new SavedScreen(rs.getLong("id"), rs.getString("name"), rs.getString("description"),
                    definition, rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to read saved screen definition", exception);
        }
    }

    private static ResponseStatusException notFound(long id) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Saved screen " + id + " was not found");
    }

    public record ScreenDefinition(String search, List<String> exchanges, FilterNode filters, Sort sort,
            List<String> columns, Boolean requireFinancialData, List<String> requiredMetrics) { }
    public record SaveScreenRequest(String name, String description, ScreenDefinition definition) { }
    public record SavedScreen(long id, String name, String description, ScreenDefinition definition,
            Instant createdAt, Instant updatedAt) { }
}