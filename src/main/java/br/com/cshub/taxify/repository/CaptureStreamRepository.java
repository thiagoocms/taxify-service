package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code capture_stream} (NSU-RN-02, 08, 09, 10, 22): plain SQL, every statement conditional so it is safe with two
 * instances. Instants are kept in UTC (NSU-RN-19). The reservation, the range and the failures are written on their
 * own (auto-commit, visible to the other instance at once); the cursor advance runs inside the transaction that stores
 * the batch (the caller's), so a rollback leaves the cursor where it was.
 */
@Repository
public class CaptureStreamRepository {

    public static final String FIRM_SCOPE = "FIRM";
    public static final String ANY = "*";

    /** One stream row. Instants in UTC. */
    public record Stream(String id, String scopeType, String scopeId, String providerKey, String retrievalMode, Long cursor,
                         Long providerFirst, Long providerLast, Instant rangeCheckedAt, String leaseOwner, Instant leaseUntil,
                         Long missingCursor, int missingAttempts, Long gapFrom, Long gapTo, Long startSearchPoint,
                         Long startSearchCursor, LocalDate startSearchLimitDate, Instant startSearchAt, String failureCode,
                         String warningCode, Instant lastSuccessAt, Instant lastFailureAt, Instant lastAttemptAt,
                         Integer lastCycleNsus, Integer lastCycleMs, Instant firstLoadDoneAt, int consecutiveFailures,
                         Instant lastUpToDateAt,
                         int lockWaitCycles, String credentialFingerprint, Instant credentialChangedAt,
                         Instant firstLoadWaitingAt) {
    }

    private static final String COLUMNS = "id, scope_type, scope_id, provider_key, retrieval_mode, cursor_value,"
            + " provider_first_cursor, provider_last_cursor, provider_range_checked_at, lease_owner, lease_until, missing_cursor,"
            + " missing_attempts, gap_from, gap_to, start_search_point, start_search_cursor, start_search_limit_date,"
            + " start_search_at, failure_code, warning_code, last_success_at, last_failure_at, last_attempt_at,"
            + " last_cycle_nsus, last_cycle_ms, first_load_done_at, consecutive_failures, last_up_to_date_at, lock_wait_cycles,"
            + " credential_fingerprint, credential_changed_at, first_load_waiting_at";

    private final NamedParameterJdbcTemplate jdbc;

    public CaptureStreamRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The firm's stream of the provider and mode, created the first time (the unique key lets one insert through). */
    public Stream ensureFirmStream(UUID firmId, String providerKey, String mode, Instant now) {
        jdbc.update("INSERT IGNORE INTO capture_stream (id, scope_type, scope_id, provider_key, retrieval_mode, document_type, side,"
                        + " missing_attempts, version, deleted, created_by, created_date)"
                        + " VALUES (:id, :scopeType, :scopeId, :provider, :mode, :any, :any, 0, 0, 0, 'system', :now)",
                params().addValue("id", UUID.randomUUID().toString()).addValue("scopeType", FIRM_SCOPE)
                        .addValue("scopeId", firmId.toString()).addValue("provider", providerKey).addValue("mode", mode)
                        .addValue("any", ANY).addValue("now", utc(now)));
        return findFirmStream(firmId, providerKey, mode).orElseThrow();
    }

    public Optional<Stream> findFirmStream(UUID firmId, String providerKey, String mode) {
        return jdbc.query("SELECT " + COLUMNS + " FROM capture_stream WHERE scope_type = :scopeType AND scope_id = :scopeId"
                        + " AND provider_key = :provider AND retrieval_mode = :mode AND document_type = :any AND side = :any"
                        + " AND deleted = 0",
                params().addValue("scopeType", FIRM_SCOPE).addValue("scopeId", firmId.toString()).addValue("provider", providerKey)
                        .addValue("mode", mode).addValue("any", ANY), MAPPER).stream().findFirst();
    }

    public Optional<Stream> findById(String id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM capture_stream WHERE id = :id", params().addValue("id", id), MAPPER)
                .stream().findFirst();
    }

    /** The firm streams of the given firms (one query - the panel). */
    public List<Stream> findFirmStreams(Collection<UUID> firmIds, String providerKey, String mode) {
        if (firmIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM capture_stream WHERE scope_type = :scopeType AND scope_id IN (:ids)"
                        + " AND provider_key = :provider AND retrieval_mode = :mode AND deleted = 0",
                params().addValue("scopeType", FIRM_SCOPE).addValue("ids", firmIds.stream().map(UUID::toString).toList())
                        .addValue("provider", providerKey).addValue("mode", mode), MAPPER);
    }

    /** NSU-RN-08: 1 = this instance holds the stream until {@code until}; 0 = another instance has it. */
    public int reserve(String id, String owner, Instant now, Instant until) {
        return jdbc.update("UPDATE capture_stream SET lease_owner = :owner, lease_until = :until, last_attempt_at = :now"
                        + " WHERE id = :id AND (lease_until IS NULL OR lease_until < :now)",
                params().addValue("id", id).addValue("owner", owner).addValue("now", utc(now)).addValue("until", utc(until)));
    }

    /** Extends this owner's lease (before each batch): 0 = the lease was lost. */
    public int renew(String id, String owner, Instant now, Instant until) {
        return jdbc.update("UPDATE capture_stream SET lease_until = :until WHERE id = :id AND lease_owner = :owner"
                        + " AND lease_until >= :now",
                params().addValue("id", id).addValue("owner", owner).addValue("now", utc(now)).addValue("until", utc(until)));
    }

    /**
     * A batch that could not be stored (not a cursor conflict): its first NSU, how many times in a row, and the code.
     * Auto-commit, outside the rolled-back transaction of the batch. @return the attempts so far
     */
    public int recordBatchFailure(String id, long from, CaptureStreamCode code, Instant at) {
        jdbc.update("UPDATE capture_stream SET failed_batch_attempts = IF(failed_batch_from <=> :from, failed_batch_attempts + 1, 1),"
                        + " failed_batch_from = :from, failure_code = :code, last_failure_at = :at WHERE id = :id",
                params().addValue("id", id).addValue("from", from).addValue("code", code.name()).addValue("at", utc(at)));
        Integer attempts = jdbc.queryForObject("SELECT failed_batch_attempts FROM capture_stream WHERE id = :id",
                params().addValue("id", id), Integer.class);
        return attempts == null ? 1 : attempts;
    }

    public void clearBatchFailure(String id) {
        jdbc.update("UPDATE capture_stream SET failed_batch_from = NULL, failed_batch_attempts = 0 WHERE id = :id",
                params().addValue("id", id));
    }

    public int release(String id, String owner) {
        return jdbc.update("UPDATE capture_stream SET lease_owner = NULL, lease_until = NULL WHERE id = :id AND lease_owner = :owner",
                params().addValue("id", id).addValue("owner", owner));
    }

    /** Every lease whose owner starts with {@code ownerPrefix} (one instance's own) given back. @return how many */
    public int releaseOwnedBy(String ownerPrefix) {
        String pattern = ownerPrefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.update("UPDATE capture_stream SET lease_owner = NULL, lease_until = NULL WHERE lease_owner LIKE :pattern",
                params().addValue("pattern", pattern));
    }

    /** Whether this instance still holds the stream at {@code now} (a lost lease stops the tick). */
    public boolean holds(String id, String owner, Instant now) {
        Integer held = jdbc.queryForObject("SELECT COUNT(*) FROM capture_stream WHERE id = :id AND lease_owner = :owner"
                + " AND lease_until >= :now", params().addValue("id", id).addValue("owner", owner).addValue("now", utc(now)), Integer.class);
        return held != null && held > 0;
    }

    public int recordRange(String id, String owner, long first, long last, Instant at) {
        return jdbc.update("UPDATE capture_stream SET provider_first_cursor = :first, provider_last_cursor = :last,"
                        + " provider_range_checked_at = :at, failure_code = NULL WHERE id = :id AND lease_owner = :owner",
                params().addValue("id", id).addValue("owner", owner).addValue("first", first).addValue("last", last)
                        .addValue("at", utc(at)));
    }

    /**
     * NSU-RN-08: the advance of the batch, in the caller's transaction - only when the cursor is still the expected one
     * and this instance still holds the stream. 0 = the caller rolls the batch back.
     */
    public int advance(String id, String owner, Long expected, long cursor, Long missingCursor, int missingAttempts,
                       CaptureStreamCode warning, Instant at) {
        return jdbc.update("UPDATE capture_stream SET cursor_value = :cursor, missing_cursor = :missing,"
                        + " missing_attempts = :attempts, warning_code = COALESCE(:warning, warning_code), last_success_at = :at,"
                        + " failure_code = NULL, version = version + 1"
                        + " WHERE id = :id AND lease_owner = :owner AND cursor_value <=> :expected",
                params().addValue("id", id).addValue("owner", owner).addValue("expected", expected).addValue("cursor", cursor)
                        .addValue("missing", missingCursor).addValue("attempts", missingAttempts)
                        .addValue("warning", warning == null ? null : warning.name()).addValue("at", utc(at)));
    }

    /** NSU-RN-09/22: the cursor placed at the start point found by the search, with what was skipped and the audit. */
    public int reposition(String id, String owner, Long expected, long cursor, Long gapFrom, Long gapTo, long point,
                          LocalDate limitDay, CaptureStreamCode warning, Instant at) {
        return jdbc.update("UPDATE capture_stream SET cursor_value = :cursor, gap_from = :gapFrom, gap_to = :gapTo,"
                        + " start_search_point = :point, start_search_cursor = :cursor, start_search_limit_date = :limitDay,"
                        + " start_search_at = :at, missing_cursor = NULL, missing_attempts = 0,"
                        + " warning_code = :warning, version = version + 1"
                        + " WHERE id = :id AND lease_owner = :owner AND cursor_value <=> :expected",
                params().addValue("id", id).addValue("owner", owner).addValue("expected", expected).addValue("cursor", cursor)
                        .addValue("gapFrom", gapFrom).addValue("gapTo", gapTo).addValue("point", point)
                        .addValue("limitDay", java.sql.Date.valueOf(limitDay))
                        .addValue("warning", warning == null ? null : warning.name()).addValue("at", utc(at)));
    }

    public void recordFailure(String id, CaptureStreamCode code, Instant at) {
        jdbc.update("UPDATE capture_stream SET failure_code = :code, last_failure_at = :at WHERE id = :id",
                params().addValue("id", id).addValue("code", code.name()).addValue("at", utc(at)));
    }

    public void recordWarning(String id, CaptureStreamCode code) {
        jdbc.update("UPDATE capture_stream SET warning_code = :code WHERE id = :id",
                params().addValue("id", id).addValue("code", code.name()));
    }

    /** A cycle that ended well without a new warning clears the old one - only while this owner holds the stream. */
    public int clearWarning(String id, String owner) {
        return jdbc.update("UPDATE capture_stream SET warning_code = NULL WHERE id = :id AND lease_owner = :owner",
                params().addValue("id", id).addValue("owner", owner));
    }

    /**
     * The end of a cycle in one write (N2-RN-27, 36): the pace of a cycle that moved the cursor ({@code nsus} &gt; 0;
     * otherwise the last measure is kept), the first time the stream got up to date, one more failure in a row or back
     * to 0, one more cycle stuck on row locks ({@code lockStuck}) or back to 0 and, when those became a failure
     * ({@code escalate}), the code {@code STORE_FAILED}. Auto-commit, after the cycle.
     */
    public int recordCycleEnd(String id, int nsus, int ms, boolean upToDate, boolean failed, boolean lockStuck, boolean escalate,
                              Instant at) {
        return jdbc.update("UPDATE capture_stream SET last_cycle_nsus = IF(:nsus > 0, :nsus, last_cycle_nsus),"
                        + " last_cycle_ms = IF(:nsus > 0, :ms, last_cycle_ms),"
                        + " first_load_done_at = IF(:upToDate AND first_load_done_at IS NULL, :at, first_load_done_at),"
                        + " last_up_to_date_at = IF(:upToDate, :at, last_up_to_date_at),"
                        + " consecutive_failures = IF(:failed, consecutive_failures + 1, 0),"
                        + " lock_wait_cycles = IF(:lockStuck, lock_wait_cycles + 1, 0),"
                        + " failure_code = IF(:escalate, :storeFailed, failure_code),"
                        + " last_failure_at = IF(:escalate, :at, last_failure_at),"
                        + " first_load_waiting_at = NULL"
                        + " WHERE id = :id",
                params().addValue("id", id).addValue("nsus", nsus).addValue("ms", ms).addValue("upToDate", upToDate)
                        .addValue("failed", failed).addValue("lockStuck", lockStuck).addValue("escalate", escalate)
                        .addValue("storeFailed", CaptureStreamCode.STORE_FAILED.name()).addValue("at", utc(at)));
    }

    /**
     * N2-RN-17 (CT-N2-19): the first fingerprint of an old stream (none yet) is only recorded - nothing is reset. Only
     * while this owner holds the stream.
     */
    public int recordCredential(String id, String owner, String fingerprint) {
        return jdbc.update("UPDATE capture_stream SET credential_fingerprint = :fingerprint WHERE id = :id AND lease_owner = :owner"
                        + " AND credential_fingerprint IS NULL",
                params().addValue("id", id).addValue("owner", owner).addValue("fingerprint", fingerprint));
    }

    /**
     * N2-RN-17: the firm's key changed with the stream on - the stream starts over before any batch: the cursor, the
     * range, the search, the batch retries and the first load go back to nothing (the search places the cursor again,
     * NSU-RN-22), with the warning {@code CREDENTIAL_CHANGED}, when it was seen and the new fingerprint. Only while this
     * owner holds the stream and the fingerprint is still the old one (0 = nothing done).
     */
    public int resetForCredential(String id, String owner, String previous, String fingerprint, Instant at) {
        return jdbc.update("UPDATE capture_stream SET cursor_value = NULL, provider_first_cursor = NULL, provider_last_cursor = NULL,"
                        + " provider_range_checked_at = NULL, missing_cursor = NULL, missing_attempts = 0, gap_from = NULL,"
                        + " gap_to = NULL, start_search_point = NULL, start_search_cursor = NULL, start_search_limit_date = NULL,"
                        + " start_search_at = NULL, failed_batch_from = NULL, failed_batch_attempts = 0, first_load_done_at = NULL,"
                        + " last_up_to_date_at = NULL, last_cycle_nsus = NULL, last_cycle_ms = NULL, failure_code = NULL,"
                        + " warning_code = :warning, credential_fingerprint = :fingerprint, credential_changed_at = :at,"
                        + " version = version + 1"
                        + " WHERE id = :id AND lease_owner = :owner AND credential_fingerprint = :previous",
                params().addValue("id", id).addValue("owner", owner).addValue("previous", previous)
                        .addValue("fingerprint", fingerprint).addValue("warning", CaptureStreamCode.CREDENTIAL_CHANGED.name())
                        .addValue("at", utc(at)));
    }

    /**
     * N2-RN-25: these streams wait their turn for the first load - only those nobody reserved since {@code since} (the
     * start of the tick: one the other instance took meanwhile is not waiting). The first time is kept; a cycle that
     * runs clears it ({@link #recordCycleEnd}).
     */
    public int markWaiting(Collection<String> ids, Instant since, Instant at) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.update("UPDATE capture_stream SET first_load_waiting_at = COALESCE(first_load_waiting_at, :at)"
                        + " WHERE id IN (:ids) AND (last_attempt_at IS NULL OR last_attempt_at < :since)",
                params().addValue("ids", ids).addValue("since", utc(since)).addValue("at", utc(at)));
    }

    private static MapSqlParameterSource params() {
        return new MapSqlParameterSource();
    }

    static Timestamp utc(Instant instant) {
        return instant == null ? null : Timestamp.valueOf(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static final RowMapper<Stream> MAPPER = (rs, i) -> new Stream(rs.getString("id"), rs.getString("scope_type"),
            rs.getString("scope_id"), rs.getString("provider_key"), rs.getString("retrieval_mode"), longOrNull(rs, "cursor_value"),
            longOrNull(rs, "provider_first_cursor"), longOrNull(rs, "provider_last_cursor"), instant(rs, "provider_range_checked_at"),
            rs.getString("lease_owner"), instant(rs, "lease_until"), longOrNull(rs, "missing_cursor"), rs.getInt("missing_attempts"),
            longOrNull(rs, "gap_from"), longOrNull(rs, "gap_to"), longOrNull(rs, "start_search_point"),
            longOrNull(rs, "start_search_cursor"),
            rs.getDate("start_search_limit_date") == null ? null : rs.getDate("start_search_limit_date").toLocalDate(),
            instant(rs, "start_search_at"), rs.getString("failure_code"), rs.getString("warning_code"),
            instant(rs, "last_success_at"), instant(rs, "last_failure_at"), instant(rs, "last_attempt_at"),
            intOrNull(rs, "last_cycle_nsus"), intOrNull(rs, "last_cycle_ms"), instant(rs, "first_load_done_at"),
            rs.getInt("consecutive_failures"), instant(rs, "last_up_to_date_at"), rs.getInt("lock_wait_cycles"),
            rs.getString("credential_fingerprint"), instant(rs, "credential_changed_at"), instant(rs, "first_load_waiting_at"));

    private static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }
}
