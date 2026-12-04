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
 * {@code state_portal_session_telemetry}: the extension's measure of each e-Fisco session (Tony, 2026-12-03). Instants in
 * Recife; no customer data, no session secret. Kept 180 days.
 */
@Repository
public class StatePortalTelemetryRepository {

    public record SessionRow(UUID id, UUID firmId, UUID userId, UUID runId, LocalDateTime startedAt, LocalDateTime firstOkAt,
                             LocalDateTime lastOkAt, LocalDateTime endedDetectedAt, String endReason, int requestsOk,
                             Integer maxIdleGapS, Integer idleBeforeEndS) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public StatePortalTelemetryRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public void insert(SessionRow row, LocalDateTime now) {
        jdbc.update("INSERT INTO state_portal_session_telemetry (id, accounting_firm_id, user_id, collection_run_id, started_at,"
                        + " first_ok_at, last_ok_at, ended_detected_at, end_reason, requests_ok, max_idle_gap_s,"
                        + " idle_before_end_s, created_date) VALUES (:id, :firm, :user, :run, :started, :firstOk, :lastOk,"
                        + " :ended, :reason, :requests, :maxIdle, :idleBefore, :now)",
                new MapSqlParameterSource().addValue("id", row.id().toString()).addValue("firm", row.firmId().toString())
                        .addValue("user", row.userId() == null ? null : row.userId().toString())
                        .addValue("run", row.runId() == null ? null : row.runId().toString())
                        .addValue("started", ts(row.startedAt())).addValue("firstOk", ts(row.firstOkAt()))
                        .addValue("lastOk", ts(row.lastOkAt())).addValue("ended", ts(row.endedDetectedAt()))
                        .addValue("reason", row.endReason()).addValue("requests", row.requestsOk())
                        .addValue("maxIdle", row.maxIdleGapS()).addValue("idleBefore", row.idleBeforeEndS())
                        .addValue("now", ts(now)));
    }

    /** The firm's sessions started since {@code since}. */
    public List<SessionRow> since(UUID firmId, LocalDateTime since) {
        return jdbc.query("SELECT id, user_id, collection_run_id, started_at, first_ok_at, last_ok_at, ended_detected_at,"
                        + " end_reason, requests_ok, max_idle_gap_s, idle_before_end_s FROM state_portal_session_telemetry"
                        + " WHERE accounting_firm_id = :firm AND started_at >= :since ORDER BY started_at",
                new MapSqlParameterSource("firm", firmId.toString()).addValue("since", ts(since)), (rs, i) -> new SessionRow(
                        UUID.fromString(rs.getString("id")), firmId, uuid(rs.getString("user_id")),
                        uuid(rs.getString("collection_run_id")), time(rs.getTimestamp("started_at")),
                        time(rs.getTimestamp("first_ok_at")), time(rs.getTimestamp("last_ok_at")),
                        time(rs.getTimestamp("ended_detected_at")), rs.getString("end_reason"), rs.getInt("requests_ok"),
                        rs.getObject("max_idle_gap_s", Integer.class), rs.getObject("idle_before_end_s", Integer.class)));
    }

    /** The retention: rows older than {@code before} are deleted. */
    public int purge(LocalDateTime before) {
        return jdbc.update("DELETE FROM state_portal_session_telemetry WHERE created_date < :before",
                new MapSqlParameterSource("before", ts(before)));
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private static UUID uuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }
}
