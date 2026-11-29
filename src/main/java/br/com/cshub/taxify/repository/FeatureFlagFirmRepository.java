package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The firms of a feature's pilot (feature_flag_firms, ROM-RN-13). Plain JDBC on the transaction's connection. A
 * soft-deleted firm is never read (ROM-RN-09): its row stays, but it is neither shown nor evaluated.
 */
@Repository
public class FeatureFlagFirmRepository {

    /** One firm of the list, for the console's detail. */
    public record FirmRow(UUID firmId, String name, LocalDateTime addedAt, String addedBy) {
    }

    private static final String VISIBLE = " JOIN accounting_firms a ON a.id = ff.accounting_firm_id AND a.deleted = 0";

    private final NamedParameterJdbcTemplate jdbc;

    public FeatureFlagFirmRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The visible firms of one feature, ordered by name. */
    public List<FirmRow> firmsOf(UUID flagId) {
        return jdbc.query("SELECT ff.accounting_firm_id, a.name, ff.created_date, ff.created_by FROM feature_flag_firms ff"
                        + VISIBLE + " WHERE ff.feature_flag_id = :flag ORDER BY a.name, ff.accounting_firm_id",
                new MapSqlParameterSource("flag", flagId.toString()),
                (rs, i) -> new FirmRow(UUID.fromString(rs.getString(1)), rs.getString(2),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toLocalDateTime(), rs.getString(4)));
    }

    /** The ids of the visible firms of one feature. */
    public Set<UUID> firmIdsOf(UUID flagId) {
        return new LinkedHashSet<>(jdbc.query("SELECT ff.accounting_firm_id FROM feature_flag_firms ff" + VISIBLE
                        + " WHERE ff.feature_flag_id = :flag ORDER BY ff.accounting_firm_id",
                new MapSqlParameterSource("flag", flagId.toString()), (rs, i) -> UUID.fromString(rs.getString(1))));
    }

    /** Every list of the catalog in one query (the snapshot): feature id → its visible firms. */
    public Map<UUID, Set<UUID>> firmsByFlag() {
        Map<UUID, Set<UUID>> byFlag = new HashMap<>();
        jdbc.query("SELECT ff.feature_flag_id, ff.accounting_firm_id FROM feature_flag_firms ff" + VISIBLE,
                rs -> {
                    byFlag.computeIfAbsent(UUID.fromString(rs.getString(1)), id -> new HashSet<>())
                            .add(UUID.fromString(rs.getString(2)));
                });
        return byFlag;
    }

    /** How many visible firms each feature has, in one query; features without any are absent. */
    public Map<UUID, Integer> countByFlag() {
        Map<UUID, Integer> counts = new HashMap<>();
        jdbc.query("SELECT ff.feature_flag_id, COUNT(*) FROM feature_flag_firms ff" + VISIBLE + " GROUP BY ff.feature_flag_id",
                rs -> {
                    counts.put(UUID.fromString(rs.getString(1)), rs.getInt(2));
                });
        return counts;
    }

    /** Of these ids, the firms that exist and are not deleted (one query). */
    public Set<UUID> existingFirms(Collection<UUID> firmIds) {
        if (firmIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.query("SELECT id FROM accounting_firms WHERE deleted = 0 AND id IN (:ids)",
                new MapSqlParameterSource("ids", firmIds.stream().map(UUID::toString).toList()),
                (rs, i) -> UUID.fromString(rs.getString(1))));
    }

    /**
     * Removes and adds firms of one feature (the caller holds the feature's lock): the firms that stay keep when and by
     * whom they were added.
     */
    public void change(UUID flagId, Collection<UUID> added, Collection<UUID> removed, String login, LocalDateTime at) {
        if (!removed.isEmpty()) {
            jdbc.update("DELETE FROM feature_flag_firms WHERE feature_flag_id = :flag AND accounting_firm_id IN (:firms)",
                    new MapSqlParameterSource("flag", flagId.toString())
                            .addValue("firms", removed.stream().map(UUID::toString).toList()));
        }
        if (added.isEmpty()) {
            return;
        }
        Timestamp stamp = Timestamp.valueOf(at);
        SqlParameterSource[] rows = added.stream()
                .map(firmId -> new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString())
                        .addValue("flag", flagId.toString()).addValue("firm", firmId.toString())
                        .addValue("by", login).addValue("at", stamp))
                .toArray(SqlParameterSource[]::new);
        // a row of a firm deleted meanwhile (hidden) may still be there: replaced, so the unique key never fails
        jdbc.batchUpdate("DELETE FROM feature_flag_firms WHERE feature_flag_id = :flag AND accounting_firm_id = :firm", rows);
        jdbc.batchUpdate("INSERT INTO feature_flag_firms (id, feature_flag_id, accounting_firm_id, created_by, created_date)"
                + " VALUES (:id, :flag, :firm, :by, :at)", rows);
    }
}
