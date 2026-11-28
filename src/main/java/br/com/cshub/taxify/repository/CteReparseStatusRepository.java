package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * {@code cte_reparse_status} (NSU-RN-34): which copied CT-e were already re-read (or found without file, unreadable,
 * failed) and leave the sweep. Plain SQL, idempotent by the primary key.
 */
@Repository
public class CteReparseStatusRepository {

    public static final String REPARSED = "REPARSED";
    public static final String WITHOUT_FILE = "WITHOUT_FILE";
    public static final String UNREADABLE = "UNREADABLE";
    public static final String FAILED = "FAILED";

    private final NamedParameterJdbcTemplate jdbc;

    public CteReparseStatusRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The next copied CT-e with a file not purged and no outcome yet, by id (keyset). */
    public List<UUID> nextBatch(String after, int size) {
        return jdbc.query("SELECT d.id FROM fiscal_documents d WHERE d.document_type = 'CTE' AND d.metadata_version = 0"
                        + " AND d.deleted = 0 AND d.xml_purged_at IS NULL AND d.xml_file_path IS NOT NULL AND d.id > :after"
                        + " AND NOT EXISTS (SELECT 1 FROM cte_reparse_status s WHERE s.document_id = d.id)"
                        + " ORDER BY d.id LIMIT :size",
                new MapSqlParameterSource().addValue("after", after).addValue("size", size),
                (rs, i) -> UUID.fromString(rs.getString(1)));
    }

    public boolean exists(UUID documentId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM cte_reparse_status WHERE document_id = :id",
                new MapSqlParameterSource().addValue("id", documentId.toString()), Integer.class);
        return count != null && count > 0;
    }

    /** The outcome of the document (the first one wins: another instance that got there first is kept). */
    public void mark(UUID documentId, String outcome, boolean keptLegacyDirection, LocalDateTime at) {
        jdbc.update("INSERT INTO cte_reparse_status (document_id, outcome, kept_legacy_direction, reparsed_at)"
                        + " VALUES (:id, :outcome, :kept, :at) ON DUPLICATE KEY UPDATE outcome = outcome",
                new MapSqlParameterSource().addValue("id", documentId.toString()).addValue("outcome", outcome)
                        .addValue("kept", keptLegacyDirection).addValue("at", Timestamp.valueOf(at)));
    }

    /** Of these CT-e, the ones re-read by the full parser (the screen's {@code parsed}). */
    public Set<UUID> reparsed(Collection<UUID> documentIds) {
        Set<UUID> result = new HashSet<>();
        if (documentIds.isEmpty()) {
            return result;
        }
        jdbc.query("SELECT document_id FROM cte_reparse_status WHERE outcome = :outcome AND document_id IN (:ids)",
                new MapSqlParameterSource().addValue("outcome", REPARSED)
                        .addValue("ids", documentIds.stream().map(UUID::toString).toList()),
                rs -> {
                    result.add(UUID.fromString(rs.getString(1)));
                });
        return result;
    }
}
