package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code firm_capture_providers} (FD-RN-43, minimal): which mode a provider captures in for a firm. The NSU row is
 * (provider, type {@code *}, side {@code *}); no row = the period mode of today.
 */
@Repository
public class FirmCaptureProviderRepository {

    public static final String ANY = "*";

    /** One firm's choice. {@code parallelUntil}: last day both modes run (NSU-RN-14); null = no parallel. */
    public record Row(String id, UUID firmId, String providerKey, String retrievalMode, boolean enabled, LocalDate validFrom,
                      LocalDate parallelUntil) {
    }

    private static final String COLUMNS = "id, accounting_firm_id, provider_key, retrieval_mode, enabled, valid_from, parallel_until";

    private final NamedParameterJdbcTemplate jdbc;

    public FirmCaptureProviderRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public Optional<Row> find(UUID firmId, String providerKey) {
        return jdbc.query("SELECT " + COLUMNS + " FROM firm_capture_providers WHERE accounting_firm_id = :firm"
                        + " AND provider_key = :provider AND document_type = :any AND side = :any AND deleted = 0",
                new MapSqlParameterSource().addValue("firm", firmId.toString()).addValue("provider", providerKey).addValue("any", ANY),
                MAPPER).stream().findFirst();
    }

    /** The firms with the provider enabled in the mode (the cursor scheduler). */
    public List<Row> findEnabled(String providerKey, String mode) {
        return jdbc.query("SELECT " + COLUMNS + " FROM firm_capture_providers WHERE provider_key = :provider"
                        + " AND retrieval_mode = :mode AND enabled = 1 AND document_type = :any AND side = :any AND deleted = 0",
                new MapSqlParameterSource().addValue("provider", providerKey).addValue("mode", mode).addValue("any", ANY), MAPPER);
    }

    /** Creates or replaces the firm's row (the unique key is firm x provider x type x side). */
    public void upsert(UUID firmId, String providerKey, String mode, boolean enabled, LocalDate validFrom, LocalDate parallelUntil,
                       String actor, LocalDateTime now) {
        jdbc.update("INSERT INTO firm_capture_providers (id, accounting_firm_id, provider_key, retrieval_mode, document_type, side,"
                        + " priority, enabled, valid_from, parallel_until, version, deleted, created_by, created_date)"
                        + " VALUES (:id, :firm, :provider, :mode, :any, :any, 0, :enabled, :validFrom, :parallelUntil, 0, 0, :actor, :now)"
                        + " ON DUPLICATE KEY UPDATE retrieval_mode = :mode, enabled = :enabled,"
                        + " valid_from = :validFrom, parallel_until = :parallelUntil, deleted = 0,"
                        + " version = version + 1, last_modified_by = :actor, last_modified_date = :now",
                new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString()).addValue("firm", firmId.toString())
                        .addValue("provider", providerKey).addValue("mode", mode).addValue("any", ANY).addValue("enabled", enabled)
                        .addValue("validFrom", validFrom == null ? null : java.sql.Date.valueOf(validFrom))
                        .addValue("parallelUntil", parallelUntil == null ? null : java.sql.Date.valueOf(parallelUntil))
                        .addValue("actor", actor).addValue("now", Timestamp.valueOf(now)));
    }

    private static final RowMapper<Row> MAPPER = (rs, i) -> new Row(rs.getString("id"),
            UUID.fromString(rs.getString("accounting_firm_id")), rs.getString("provider_key"), rs.getString("retrieval_mode"),
            rs.getBoolean("enabled"), rs.getDate("valid_from") == null ? null : rs.getDate("valid_from").toLocalDate(),
            rs.getDate("parallel_until") == null ? null : rs.getDate("parallel_until").toLocalDate());
}
