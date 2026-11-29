package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code firm_capture_providers} (FD-RN-43, minimal): which mode a provider captures in for a firm. The NSU row is
 * (provider, type {@code *}, side {@code *}); no row = the period mode of today. The exit of the parallel (N2-RN-02) is
 * written only by {@link #approveExit} (conditional: the first approval wins) and cleared by {@link #clearExit}.
 */
@Repository
public class FirmCaptureProviderRepository {

    public static final String ANY = "*";

    /**
     * One firm's choice. {@code parallelUntil}: the target date of the parallel (N2-RN-01; no longer decides the mode);
     * {@code exitApprovedAt} (UTC): null = still in the parallel; {@code streakFrom}: the first day of the exit
     * criterion's streak after a return to the parallel (null = since {@code validFrom}).
     */
    public record Row(String id, UUID firmId, String providerKey, String retrievalMode, boolean enabled, LocalDate validFrom,
                      LocalDate parallelUntil, Instant exitApprovedAt, String exitApprovedBy, String exitKind,
                      String exitReason, LocalDate streakFrom) {

        public boolean exitApproved() {
            return exitApprovedAt != null;
        }
    }

    private static final String COLUMNS = "id, accounting_firm_id, provider_key, retrieval_mode, enabled, valid_from, parallel_until,"
            + " parallel_exit_approved_at, parallel_exit_approved_by, parallel_exit_kind, parallel_exit_reason, parallel_streak_from";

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

    /** Creates or replaces the firm's row (the unique key is firm x provider x type x side). The exit is not touched. */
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
                        .addValue("validFrom", date(validFrom)).addValue("parallelUntil", date(parallelUntil))
                        .addValue("actor", actor).addValue("now", Timestamp.valueOf(now)));
    }

    /**
     * N2-RN-02: records the exit of the parallel only if none is recorded yet ({@code WHERE parallel_exit_approved_at IS
     * NULL}), so of two instances approving at once one writes and the other gets 0.
     */
    public int approveExit(UUID firmId, String providerKey, Instant approvedAt, String approvedBy, String kind, String reason,
                           String snapshot, LocalDateTime now) {
        return jdbc.update("UPDATE firm_capture_providers SET parallel_exit_approved_at = :at, parallel_exit_approved_by = :by,"
                        + " parallel_exit_kind = :kind, parallel_exit_reason = :reason, parallel_exit_snapshot = :snapshot,"
                        + " version = version + 1, last_modified_by = :actorShort, last_modified_date = :now"
                        + " WHERE accounting_firm_id = :firm AND provider_key = :provider AND document_type = :any AND side = :any"
                        + " AND deleted = 0 AND enabled = 1 AND parallel_exit_approved_at IS NULL",
                new MapSqlParameterSource().addValue("at", CaptureStreamRepository.utc(approvedAt)).addValue("by", approvedBy)
                        .addValue("kind", kind).addValue("reason", reason).addValue("snapshot", snapshot)
                        .addValue("actorShort", truncate(approvedBy, 50)).addValue("now", Timestamp.valueOf(now))
                        .addValue("firm", firmId.toString()).addValue("provider", providerKey).addValue("any", ANY));
    }

    /**
     * N2-RN-03: back to the parallel - the exit is cleared and the criterion's streak starts again on {@code streakFrom}.
     * Returns the rows changed (0 = nothing was approved).
     */
    public int clearExit(UUID firmId, String providerKey, LocalDate streakFrom) {
        return jdbc.update("UPDATE firm_capture_providers SET parallel_exit_approved_at = NULL, parallel_exit_approved_by = NULL,"
                        + " parallel_exit_kind = NULL, parallel_exit_reason = NULL, parallel_exit_snapshot = NULL,"
                        + " parallel_streak_from = :streakFrom, version = version + 1"
                        + " WHERE accounting_firm_id = :firm AND provider_key = :provider AND document_type = :any AND side = :any"
                        + " AND deleted = 0 AND parallel_exit_approved_at IS NOT NULL",
                new MapSqlParameterSource().addValue("streakFrom", date(streakFrom)).addValue("firm", firmId.toString())
                        .addValue("provider", providerKey).addValue("any", ANY));
    }

    private static Date date(LocalDate value) {
        return value == null ? null : Date.valueOf(value);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private static LocalDate localDate(ResultSet rs, String column) throws SQLException {
        Date value = rs.getDate(column);
        return value == null ? null : value.toLocalDate();
    }

    private static final RowMapper<Row> MAPPER = (rs, i) -> new Row(rs.getString("id"),
            UUID.fromString(rs.getString("accounting_firm_id")), rs.getString("provider_key"), rs.getString("retrieval_mode"),
            rs.getBoolean("enabled"), localDate(rs, "valid_from"), localDate(rs, "parallel_until"),
            CaptureStreamRepository.instant(rs, "parallel_exit_approved_at"), rs.getString("parallel_exit_approved_by"),
            rs.getString("parallel_exit_kind"), rs.getString("parallel_exit_reason"), localDate(rs, "parallel_streak_from"));
}
