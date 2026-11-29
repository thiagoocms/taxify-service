package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.capture.nsu.NsuCounters;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * {@code capture_stream_daily_stats} (NSU-RN-12): one atomic upsert per batch, {@code x = x + :n}, safe with two
 * instances. Counts only.
 */
@Repository
public class CaptureStreamStatsRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public CaptureStreamStatsRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** Adds the counters to the stream's day (Recife); nothing when all are zero. */
    public void add(String streamId, LocalDate day, NsuCounters counters, LocalDateTime now) {
        Map<String, Integer> values = counters.asColumns();
        if (values.values().stream().allMatch(value -> value == 0)) {
            return;
        }
        String columns = String.join(", ", values.keySet());
        String placeholders = values.keySet().stream().map(column -> ":" + column).collect(Collectors.joining(", "));
        String updates = values.keySet().stream().map(column -> column + " = " + column + " + :" + column)
                .collect(Collectors.joining(", "));
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString())
                .addValue("streamId", streamId).addValue("day", java.sql.Date.valueOf(day)).addValue("now", Timestamp.valueOf(now));
        values.forEach(params::addValue);
        jdbc.update("INSERT INTO capture_stream_daily_stats (id, stream_id, stat_date, " + columns + ", created_date)"
                + " VALUES (:id, :streamId, :day, " + placeholders + ", :now)"
                + " ON DUPLICATE KEY UPDATE " + updates + ", last_modified_date = :now", params);
    }

    /**
     * N2-RN-42 and 07a, one upsert per cycle: the day's scheduled ticks, those that ended up to date (C5) and the most
     * failures in a row the stream had (C4, only grows).
     */
    public void recordTick(String streamId, LocalDate day, int ticks, int ticksUpToDate, int consecutiveFailures,
                           LocalDateTime now) {
        jdbc.update("INSERT INTO capture_stream_daily_stats (id, stream_id, stat_date, ticks, ticks_up_to_date,"
                        + " max_consecutive_failures, created_date) VALUES (:id, :streamId, :day, :ticks, :upToDate, :failures, :now)"
                        + " ON DUPLICATE KEY UPDATE ticks = ticks + :ticks, ticks_up_to_date = ticks_up_to_date + :upToDate,"
                        + " max_consecutive_failures = GREATEST(max_consecutive_failures, :failures), last_modified_date = :now",
                new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString()).addValue("streamId", streamId)
                        .addValue("day", java.sql.Date.valueOf(day)).addValue("ticks", ticks).addValue("upToDate", ticksUpToDate)
                        .addValue("failures", consecutiveFailures).addValue("now", Timestamp.valueOf(now)));
    }

    /** The criterion's counters of one stream on a day (all 0 without a row). */
    public DayCounters day(String streamId, LocalDate day) {
        List<DayCounters> rows = jdbc.query("SELECT ticks, ticks_up_to_date, period_events_found, max_consecutive_failures"
                        + " FROM capture_stream_daily_stats WHERE stream_id = :streamId AND stat_date = :day",
                new MapSqlParameterSource().addValue("streamId", streamId).addValue("day", java.sql.Date.valueOf(day)),
                (rs, i) -> new DayCounters(rs.getInt("ticks"), rs.getInt("ticks_up_to_date"), rs.getInt("period_events_found"),
                        rs.getInt("max_consecutive_failures")));
        return rows.isEmpty() ? new DayCounters(0, 0, 0, 0) : rows.getFirst();
    }

    /** What a stream did on a day, for the console's list and the health (N2-RN-37, 39). */
    public record DayStats(int requests, int fetched, int storedNew, int unmatched, int parseErrors, int skippedNsu,
                           int discardedTooOld) {
        public static final DayStats NONE = new DayStats(0, 0, 0, 0, 0, 0, 0);
    }

    /** The day's numbers of each stream, one query (streams without a row are absent). */
    public Map<String, DayStats> dayStats(Collection<String> streamIds, LocalDate day) {
        Map<String, DayStats> stats = new java.util.HashMap<>();
        if (streamIds.isEmpty()) {
            return stats;
        }
        jdbc.query("SELECT stream_id, requests, fetched, stored_new, unmatched, parse_errors, skipped_nsu, discarded_too_old"
                        + " FROM capture_stream_daily_stats WHERE stat_date = :day AND stream_id IN (:ids)",
                new MapSqlParameterSource().addValue("day", java.sql.Date.valueOf(day)).addValue("ids", streamIds),
                (org.springframework.jdbc.core.RowMapper<Void>) (rs, i) -> {
                    stats.put(rs.getString("stream_id"), new DayStats(rs.getInt("requests"), rs.getInt("fetched"),
                            rs.getInt("stored_new"), rs.getInt("unmatched"), rs.getInt("parse_errors"), rs.getInt("skipped_nsu"),
                            rs.getInt("discarded_too_old")));
                    return null;
                });
        return stats;
    }

    /** The counters of a day the exit criterion reads (N2-RN-07, 07a, 07b). */
    public record DayCounters(int ticks, int ticksUpToDate, int periodEventsFound, int maxConsecutiveFailures) {
    }

    /** The sum of each counter over the streams on a day (the platform's aggregate panel). */
    public Map<String, Long> totals(Collection<String> streamIds, LocalDate day) {
        Map<String, Long> totals = new LinkedHashMap<>();
        NsuCounters.COLUMNS.forEach(column -> totals.put(column, 0L));
        if (streamIds.isEmpty()) {
            return totals;
        }
        String sums = NsuCounters.COLUMNS.stream().map(column -> "COALESCE(SUM(" + column + "), 0) AS " + column)
                .collect(Collectors.joining(", "));
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + sums + " FROM capture_stream_daily_stats"
                + " WHERE stat_date = :day AND stream_id IN (:ids)", new MapSqlParameterSource()
                .addValue("day", java.sql.Date.valueOf(day)).addValue("ids", streamIds));
        if (!rows.isEmpty()) {
            rows.getFirst().forEach((column, value) -> totals.put(column.toLowerCase(java.util.Locale.ROOT),
                    value == null ? 0L : ((Number) value).longValue()));
        }
        return totals;
    }

    /** Rows older than {@code before} (retention, 400 days). */
    public int purgeBefore(LocalDate before) {
        return jdbc.update("DELETE FROM capture_stream_daily_stats WHERE stat_date < :before",
                new MapSqlParameterSource().addValue("before", java.sql.Date.valueOf(before)));
    }
}
