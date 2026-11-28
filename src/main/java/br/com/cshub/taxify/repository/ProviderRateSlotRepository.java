package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * {@code provider_rate_slots} (FD-RN-45): the calls of a provider lane and credential in a minute (UTC), counted in the
 * database so two instances share the limit. Called through {@code ProviderRateLimiter}, in a transaction of its own.
 */
@Repository
public class ProviderRateSlotRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public ProviderRateSlotRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The row of the minute, then {@code used + 1} only below the limit: true = the call may go. */
    public boolean tryAcquire(String providerKey, String lane, String scopeKey, LocalDateTime minute, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("provider", providerKey).addValue("lane", lane)
                .addValue("scope", scopeKey).addValue("minute", Timestamp.valueOf(minute)).addValue("limit", limit);
        jdbc.update("INSERT IGNORE INTO provider_rate_slots (provider_key, lane, scope_key, slot_minute, used)"
                + " VALUES (:provider, :lane, :scope, :minute, 0)", params);
        return jdbc.update("UPDATE provider_rate_slots SET used = used + 1 WHERE provider_key = :provider AND lane = :lane"
                + " AND scope_key = :scope AND slot_minute = :minute AND used < :limit", params) == 1;
    }

    public int used(String providerKey, String lane, String scopeKey, LocalDateTime minute) {
        Integer used = jdbc.query("SELECT used FROM provider_rate_slots WHERE provider_key = :provider AND lane = :lane"
                        + " AND scope_key = :scope AND slot_minute = :minute",
                new MapSqlParameterSource().addValue("provider", providerKey).addValue("lane", lane).addValue("scope", scopeKey)
                        .addValue("minute", Timestamp.valueOf(minute)),
                rs -> rs.next() ? rs.getInt(1) : 0);
        return used == null ? 0 : used;
    }

    public int purgeBefore(LocalDateTime before) {
        return jdbc.update("DELETE FROM provider_rate_slots WHERE slot_minute < :before",
                new MapSqlParameterSource().addValue("before", Timestamp.valueOf(before)));
    }
}
