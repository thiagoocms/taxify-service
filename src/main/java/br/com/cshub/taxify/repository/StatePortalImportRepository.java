package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * {@code state_portal_imports} (spec 2026-12-04, PES-RN-12, 6.3): one row per import with only counts - never a file
 * name, key, CNPJ or value.
 */
@Repository
public class StatePortalImportRepository {

    /** One import of the history; {@code totals} is the JSON of counts as stored. */
    public record ImportRow(UUID id, LocalDateTime createdAt, String userName, int files, String totals,
                            UUID collectionRunId) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public StatePortalImportRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public void insert(UUID id, UUID firmId, UUID userId, String providerKey, int files, String totals, UUID runId,
                       LocalDateTime at) {
        jdbc.update("INSERT INTO state_portal_imports (id, accounting_firm_id, user_id, provider_key, files, totals,"
                        + " collection_run_id, created_date) VALUES (:id, :firm, :user, :provider, :files, :totals, :run, :at)",
                new MapSqlParameterSource().addValue("id", id.toString()).addValue("firm", firmId.toString())
                        .addValue("user", userId == null ? null : userId.toString()).addValue("provider", providerKey)
                        .addValue("files", files).addValue("totals", totals)
                        .addValue("run", runId == null ? null : runId.toString()).addValue("at", Timestamp.valueOf(at)));
    }

    /** 6.3: newest first; {@code userId} not null = only that user's imports (the FISCAL). */
    public List<ImportRow> page(UUID firmId, UUID userId, int page, int size) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("firm", firmId.toString())
                .addValue("limit", size).addValue("offset", page * size);
        StringBuilder sql = new StringBuilder("SELECT i.id, i.created_date, u.name AS user_name, i.files, i.totals,"
                + " i.collection_run_id FROM state_portal_imports i LEFT JOIN users u ON u.id = i.user_id"
                + " WHERE i.accounting_firm_id = :firm");
        if (userId != null) {
            sql.append(" AND i.user_id = :user");
            params.addValue("user", userId.toString());
        }
        sql.append(" ORDER BY i.created_date DESC, i.id LIMIT :limit OFFSET :offset");
        return jdbc.query(sql.toString(), params, (rs, i) -> new ImportRow(UUID.fromString(rs.getString("id")),
                rs.getTimestamp("created_date").toLocalDateTime(), rs.getString("user_name"), rs.getInt("files"),
                rs.getString("totals"), rs.getString("collection_run_id") == null ? null
                : UUID.fromString(rs.getString("collection_run_id"))));
    }

    public long count(UUID firmId, UUID userId) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("firm", firmId.toString());
        String sql = "SELECT COUNT(*) FROM state_portal_imports WHERE accounting_firm_id = :firm";
        if (userId != null) {
            sql += " AND user_id = :user";
            params.addValue("user", userId.toString());
        }
        Long count = jdbc.queryForObject(sql, params, Long.class);
        return count == null ? 0 : count;
    }
}
