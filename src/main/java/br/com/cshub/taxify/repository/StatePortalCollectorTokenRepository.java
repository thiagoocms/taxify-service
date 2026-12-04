package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;

/** {@code state_portal_collector_tokens}: the collector tokens issued (only the {@code jti}), their validity and revocation. */
@Repository
public class StatePortalCollectorTokenRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public StatePortalCollectorTokenRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public void insert(String jti, UUID firmId, UUID userId, String uf, LocalDateTime now, LocalDateTime expiresAt) {
        jdbc.update("INSERT INTO state_portal_collector_tokens (jti, accounting_firm_id, user_id, uf, created_date, expires_at)"
                        + " VALUES (:jti, :firm, :user, :uf, :now, :expires)",
                new MapSqlParameterSource("jti", jti).addValue("firm", firmId.toString()).addValue("user", userId.toString())
                        .addValue("uf", uf).addValue("now", Timestamp.valueOf(now)).addValue("expires", Timestamp.valueOf(expiresAt)));
    }

    /** The token is known, of this user, not revoked and within its validity. */
    public boolean active(String jti, UUID userId, LocalDateTime now) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM state_portal_collector_tokens WHERE jti = :jti"
                        + " AND user_id = :user AND revoked_at IS NULL AND expires_at > :now",
                new MapSqlParameterSource("jti", jti).addValue("user", userId.toString()).addValue("now", Timestamp.valueOf(now)),
                Integer.class);
        return count != null && count > 0;
    }

    /** "Desconectar": every active token of the user for the UF. */
    public int revokeAll(UUID userId, String uf, LocalDateTime now) {
        return jdbc.update("UPDATE state_portal_collector_tokens SET revoked_at = :now WHERE user_id = :user AND uf = :uf"
                        + " AND revoked_at IS NULL AND expires_at > :now",
                new MapSqlParameterSource("user", userId.toString()).addValue("uf", uf).addValue("now", Timestamp.valueOf(now)));
    }

    /** Housekeeping: tokens expired before {@code before}. */
    public int purge(LocalDateTime before) {
        return jdbc.update("DELETE FROM state_portal_collector_tokens WHERE expires_at < :before",
                new MapSqlParameterSource("before", Timestamp.valueOf(before)));
    }
}
