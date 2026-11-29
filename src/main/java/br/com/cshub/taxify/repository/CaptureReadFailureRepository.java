package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.capture.nsu.NotDeliveredRetry;
import br.com.cshub.taxify.domain.capture.nsu.ReadFailure;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.enumerated.ReadFailureStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code capture_read_failures} (N2-RN-29 to 33): plain SQL, counts and closed-list codes only. The inserts of a batch
 * run in the caller's transaction (the one that advances the cursor), so a batch that rolls back leaves no row
 * (N2-RN-31). Instants in UTC.
 */
@Repository
public class CaptureReadFailureRepository {

    private static final String OPEN = "('PENDING', 'STILL_FAILING')";

    /** One row, as the console lists it. */
    public record Row(String id, String streamId, UUID firmId, long lotFrom, long lotTo, Long nsu, String reason,
                      String rootElement, String rootNamespace, String status, int attempts, int readerVersion,
                      Instant detectedAt,
                      Instant lastAttemptAt) {
    }

    /**
     * The open failures of a stream: {@code pending}, {@code stillFailing} and the pending ones older than 48 h;
     * {@code notDeliveredLost}: the NSUs not delivered whose reconsulta expired recently (NSU-RN-10, health).
     */
    public record OpenCounts(int pending, int stillFailing, int pendingOverLimit, int notDeliveredLost) {
        public static final OpenCounts NONE = new OpenCounts(0, 0, 0, 0);

        public int open() {
            return pending + stillFailing;
        }
    }

    /** One line of the summary by reason. */
    public record SummaryRow(String reason, String rootElement, String rootNamespace, String status, long count) {
    }

    private static final String COLUMNS = "f.id, f.stream_id, s.scope_id, f.lot_from, f.lot_to, f.nsu, f.reason, f.root_element,"
            + " f.root_namespace,"
            + " f.status, f.attempts, f.reader_version, f.detected_at, f.last_attempt_at";
    private static final RowMapper<Row> MAPPER = (rs, i) -> new Row(rs.getString("id"), rs.getString("stream_id"),
            UUID.fromString(rs.getString("scope_id")), rs.getLong("lot_from"), rs.getLong("lot_to"), longOrNull(rs, "nsu"),
            rs.getString("reason"), rs.getString("root_element"), rs.getString("root_namespace"), rs.getString("status"), rs.getInt("attempts"),
            rs.getInt("reader_version"), CaptureStreamRepository.instant(rs, "detected_at"),
            CaptureStreamRepository.instant(rs, "last_attempt_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public CaptureReadFailureRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The failures of one lot, in the caller's transaction (N2-RN-31). */
    public void insertAll(String streamId, long lotFrom, long lotTo, List<ReadFailure> failures, int readerVersion, Instant now) {
        if (failures.isEmpty()) {
            return;
        }
        List<SqlParameterSource> batch = new ArrayList<>(failures.size());
        for (ReadFailure failure : failures) {
            batch.add(new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString()).addValue("streamId", streamId)
                    .addValue("lotFrom", lotFrom).addValue("lotTo", lotTo).addValue("nsu", failure.nsu())
                    .addValue("reason", failure.reason().name()).addValue("root", failure.rootElement()).addValue("namespace", failure.rootNamespace())
                    .addValue("ingestion", failure.ingestionReason()).addValue("status", ReadFailureStatus.PENDING.name())
                    .addValue("version", readerVersion).addValue("now", CaptureStreamRepository.utc(now))
                    // NSU-RN-10: an NSU not delivered is due for its reconsulta on its own, without a request
                    .addValue("due", failure.reason() == ReadFailureReason.NOT_DELIVERED
                            ? CaptureStreamRepository.utc(NotDeliveredRetry.firstAt(now)) : null));
        }
        jdbc.batchUpdate("INSERT INTO capture_read_failures (id, stream_id, lot_from, lot_to, nsu, reason, root_element,"
                + " root_namespace, ingestion_reason, status, attempts, reader_version, detected_at, reprocess_requested_at,"
                + " created_by, created_date)"
                + " VALUES (:id, :streamId, :lotFrom, :lotTo, :nsu, :reason, :root, :namespace, :ingestion, :status, 0, :version, :now,"
                + " :due, 'system', :now)", batch.toArray(new SqlParameterSource[0]));
    }

    /** A failure found again by a reprocess, one row per NSU (N2-RN-32), already {@code STILL_FAILING}. */
    public void insertStillFailing(String streamId, long lotFrom, long lotTo, ReadFailure failure, int readerVersion, Instant now) {
        jdbc.update("INSERT INTO capture_read_failures (id, stream_id, lot_from, lot_to, nsu, reason, root_element,"
                        + " root_namespace, ingestion_reason, status, attempts, reader_version, detected_at, last_attempt_at, created_by, created_date)"
                        + " VALUES (:id, :streamId, :lotFrom, :lotTo, :nsu, :reason, :root, :namespace, :ingestion, 'STILL_FAILING', 1,"
                        + " :version, :now, :now, 'system', :now)",
                new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString()).addValue("streamId", streamId)
                        .addValue("lotFrom", lotFrom).addValue("lotTo", lotTo).addValue("nsu", failure.nsu())
                        .addValue("reason", failure.reason().name()).addValue("root", failure.rootElement()).addValue("namespace", failure.rootNamespace())
                        .addValue("ingestion", failure.ingestionReason()).addValue("version", readerVersion)
                        .addValue("now", CaptureStreamRepository.utc(now)));
    }

    /**
     * N2-RN-32: the open failures of the stream the cycle must try again - asked for by the platform
     * ({@code reprocess_requested_at}) or, with {@code auto}, recorded by an older reader. A request in the future is the
     * next reconsulta of an NSU not delivered (NSU-RN-10): not due yet.
     */
    public List<Row> findDue(String streamId, int readerVersion, boolean auto, int limit, Instant now) {
        return jdbc.query("SELECT " + COLUMNS + " FROM capture_read_failures f JOIN capture_stream s ON s.id = f.stream_id"
                        + " WHERE f.stream_id = :streamId AND f.status IN " + OPEN
                        + " AND (f.reprocess_requested_at <= :now OR (:auto AND f.reader_version < :version"
                        + " AND f.reason <> 'NOT_DELIVERED'))"
                        + " ORDER BY f.detected_at, f.id LIMIT :limit",
                new MapSqlParameterSource().addValue("streamId", streamId).addValue("auto", auto)
                        .addValue("version", readerVersion).addValue("limit", limit)
                        .addValue("now", CaptureStreamRepository.utc(now)), MAPPER);
    }

    /**
     * NSU-RN-10: a reconsulta of an NSU not delivered that found nothing again - one more attempt and the next one at
     * {@code nextAt}, or, with {@code nextAt} null (attempts over), {@code EXPIRED}. {@code attempts} is assigned last:
     * MySQL evaluates the assignments in order.
     */
    public int retryNotDelivered(String id, Instant nextAt, int readerVersion, Instant now) {
        return jdbc.update("UPDATE capture_read_failures SET status = IF(:next IS NULL, 'EXPIRED', 'STILL_FAILING'),"
                        + " reprocess_requested_at = :next, closed_at = IF(:next IS NULL, :now, NULL),"
                        + " reader_version = :version, last_attempt_at = :now, last_modified_by = 'system',"
                        + " last_modified_date = :now, attempts = attempts + 1"
                        + " WHERE id = :id AND status IN " + OPEN,
                new MapSqlParameterSource().addValue("id", id).addValue("version", readerVersion)
                        .addValue("next", nextAt == null ? null : CaptureStreamRepository.utc(nextAt))
                        .addValue("now", CaptureStreamRepository.utc(now)));
    }

    /** The other open rows of the same lot (no NSU known): a lot with two broken documents has two of them. */
    public List<String> findOpenLotRowIds(String streamId, long lotFrom, long lotTo, String exceptId) {
        return jdbc.queryForList("SELECT id FROM capture_read_failures WHERE stream_id = :streamId AND lot_from = :from"
                        + " AND lot_to = :to AND nsu IS NULL AND status IN " + OPEN + " AND id <> :id",
                new MapSqlParameterSource().addValue("streamId", streamId).addValue("from", lotFrom).addValue("to", lotTo)
                        .addValue("id", exceptId), String.class);
    }

    /** The row tried again: its new state ({@code closed} for a final one), one more attempt, the request cleared. */
    public int finishAttempt(String id, ReadFailureStatus status, int readerVersion, Instant now) {
        return jdbc.update("UPDATE capture_read_failures SET status = :status, attempts = attempts + 1,"
                        + " reader_version = :version, last_attempt_at = :now, reprocess_requested_at = NULL,"
                        + " closed_at = IF(:closed, :now, NULL), last_modified_by = 'system', last_modified_date = :now"
                        + " WHERE id = :id AND status IN " + OPEN,
                new MapSqlParameterSource().addValue("id", id).addValue("status", status.name()).addValue("version", readerVersion)
                        .addValue("closed", !status.open()).addValue("now", CaptureStreamRepository.utc(now)));
    }

    /** The open failures whose whole lot already left the provider's window (it keeps 90 days): no call, just closed. */
    public int expireBefore(String streamId, long providerFirstCursor, Instant now) {
        return jdbc.update("UPDATE capture_read_failures SET status = 'EXPIRED', closed_at = :now,"
                        + " reprocess_requested_at = NULL, last_modified_by = 'system', last_modified_date = :now"
                        + " WHERE stream_id = :streamId AND status IN " + OPEN + " AND lot_to < :first",
                new MapSqlParameterSource().addValue("streamId", streamId).addValue("first", providerFirstCursor)
                        .addValue("now", CaptureStreamRepository.utc(now)));
    }

    /** N2-RN-17: the stream started over with another account - its open failures (of the old one) expire. */
    public int expireAll(String streamId, Instant now) {
        return jdbc.update("UPDATE capture_read_failures SET status = 'EXPIRED', closed_at = :now,"
                        + " reprocess_requested_at = NULL, last_modified_by = 'system', last_modified_date = :now"
                        + " WHERE stream_id = :streamId AND status IN " + OPEN,
                new MapSqlParameterSource().addValue("streamId", streamId).addValue("now", CaptureStreamRepository.utc(now)));
    }

    /** The platform asks for a reprocess: {@code ids} null = every open failure of the firm's stream. Returns how many. */
    public int requestReprocess(String streamId, Collection<String> ids, Instant now) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("streamId", streamId)
                .addValue("now", CaptureStreamRepository.utc(now));
        String filter = "";
        if (ids != null) {
            if (ids.isEmpty()) {
                return 0;
            }
            filter = " AND id IN (:ids)";
            params.addValue("ids", ids);
        }
        return jdbc.update("UPDATE capture_read_failures SET reprocess_requested_at = :now WHERE stream_id = :streamId"
                + " AND status IN " + OPEN + filter, params);
    }

    /** As below, without the expired NSUs not delivered (the panels). */
    public Map<String, OpenCounts> openCounts(Collection<String> streamIds, Instant olderThan) {
        return openCounts(streamIds, olderThan, null);
    }

    /**
     * The open failures of each stream, one grouped query (health and panels). Streams without any are absent.
     * {@code lostSince} (null = not counted): the NSUs not delivered that expired at or after it (NSU-RN-10).
     */
    public Map<String, OpenCounts> openCounts(Collection<String> streamIds, Instant olderThan, Instant lostSince) {
        Map<String, OpenCounts> counts = new HashMap<>();
        if (streamIds.isEmpty()) {
            return counts;
        }
        String lost = lostSince == null ? ""
                : " OR (status = 'EXPIRED' AND reason = 'NOT_DELIVERED' AND closed_at >= :lostSince)";
        jdbc.query("SELECT stream_id, SUM(status = 'PENDING') AS pending, SUM(status = 'STILL_FAILING') AS failing,"
                        + " SUM(status = 'PENDING' AND detected_at < :limit) AS old, SUM(status = 'EXPIRED') AS lost"
                        + " FROM capture_read_failures WHERE stream_id IN (:ids) AND (status IN " + OPEN + lost + ")"
                        + " GROUP BY stream_id",
                new MapSqlParameterSource().addValue("ids", streamIds).addValue("limit", CaptureStreamRepository.utc(olderThan))
                        .addValue("lostSince", lostSince == null ? null : CaptureStreamRepository.utc(lostSince)),
                (RowMapper<Void>) (rs, i) -> {
                    counts.put(rs.getString("stream_id"), new OpenCounts(rs.getInt("pending"), rs.getInt("failing"),
                            rs.getInt("old"), rs.getInt("lost")));
                    return null;
                });
        return counts;
    }

    /** The console's list, newest first; {@code firmId}, {@code statuses} and {@code reason} are optional filters. */
    public List<Row> page(UUID firmId, Collection<String> statuses, String reason, int limit, long offset) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("limit", limit).addValue("offset", offset);
        return jdbc.query("SELECT " + COLUMNS + " FROM capture_read_failures f JOIN capture_stream s ON s.id = f.stream_id"
                + where(firmId, statuses, reason, params) + " ORDER BY f.detected_at DESC, f.id LIMIT :limit OFFSET :offset",
                params, MAPPER);
    }

    public long count(UUID firmId, Collection<String> statuses, String reason) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM capture_read_failures f JOIN capture_stream s ON s.id = f.stream_id"
                + where(firmId, statuses, reason, params), params, Long.class);
        return total == null ? 0 : total;
    }

    /** {@code [{reason, rootElement, rootNamespace, status, count}]}, the biggest first. */
    public List<SummaryRow> summary(UUID firmId) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return jdbc.query("SELECT f.reason, f.root_element, f.root_namespace, f.status, COUNT(*) AS total FROM capture_read_failures f"
                        + " JOIN capture_stream s ON s.id = f.stream_id" + where(firmId, null, null, params)
                        + " GROUP BY f.reason, f.root_element, f.root_namespace, f.status ORDER BY total DESC, f.reason, f.root_element,"
                        + " f.root_namespace, f.status",
                params, (rs, i) -> new SummaryRow(rs.getString("reason"), rs.getString("root_element"), rs.getString("root_namespace"),
                        rs.getString("status"), rs.getLong("total")));
    }

    /** Failures closed before {@code before} (retention, 180 days). */
    public int purgeClosedBefore(Instant before) {
        return jdbc.update("DELETE FROM capture_read_failures WHERE closed_at IS NOT NULL AND closed_at < :before",
                new MapSqlParameterSource().addValue("before", CaptureStreamRepository.utc(before)));
    }

    private static String where(UUID firmId, Collection<String> statuses, String reason, MapSqlParameterSource params) {
        StringBuilder where = new StringBuilder(" WHERE s.deleted = 0 AND s.scope_type = 'FIRM'");
        if (firmId != null) {
            where.append(" AND s.scope_id = :firmId");
            params.addValue("firmId", firmId.toString());
        }
        if (statuses != null && !statuses.isEmpty()) {
            where.append(" AND f.status IN (:statuses)");
            params.addValue("statuses", statuses);
        }
        if (reason != null) {
            where.append(" AND f.reason = :reason");
            params.addValue("reason", reason);
        }
        return where.toString();
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
