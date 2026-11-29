package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

/**
 * The catalog's revision counter (feature_flag_revision, ROM-RN-08): one row, {@code id = 1}. Read by every instance at
 * each refresh (one query); incremented in the transaction of each console change.
 */
@Repository
public class FeatureFlagRevisionRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public FeatureFlagRevisionRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The current revision; 0 when the row is missing (the seed did not run). */
    public long current() {
        List<Long> revision = jdbc.query("SELECT revision FROM feature_flag_revision WHERE id = 1", new MapSqlParameterSource(),
                (rs, i) -> rs.getLong(1));
        return revision.isEmpty() ? 0L : revision.getFirst();
    }

    /**
     * {@code revision = revision + 1} in the caller's transaction (the row stays locked until it ends, so two changes
     * get two numbers); creates the row when missing. The new revision.
     */
    public long increment(LocalDateTime at) {
        MapSqlParameterSource params = new MapSqlParameterSource("at", Timestamp.valueOf(at));
        int updated = jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1, updated_at = :at WHERE id = 1", params);
        if (updated == 0) {
            jdbc.update("INSERT INTO feature_flag_revision (id, revision, updated_at) VALUES (1, 1, :at)", params);
        }
        return current();
    }
}
