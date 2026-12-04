package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.enumerated.CollectionDayStatus;
import br.com.cshub.taxify.enumerated.CollectionGranularity;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The collector's tables (spec 2026-12-04, section 7, phase 1b): the runs ({@code state_portal_collection_runs}), the
 * daily quota ({@code state_portal_collector_daily}) and the cursor of days ({@code state_portal_collection_days}). Plain
 * SQL; every statement is scoped by the firm. The one active run per firm and the daily quota are safe with two
 * instances: a unique key on {@code active_firm_id} and a row lock on the day.
 */
@Repository
public class StatePortalCollectorRepository {

    /** A run, as stored. */
    public record RunRow(UUID id, UUID firmId, UUID userId, String userName, String extensionVersion, String phase,
                         String mode, String runType, String status, String stopReason, Integer httpStatus, int requests,
                         int granted, int captchas, int queries, int pages, int downloads, int skippedTooMany, int daysDone,
                         int zipsAccepted, int importFailures, String importTotals, String planItems,
                         LocalDateTime startedAt, LocalDateTime heartbeatAt, LocalDateTime finishedAt) {
    }

    /** A cursor row of the firm. */
    public record DayRow(UUID companyId, String model, LocalDate day, CollectionDayStatus status,
                         CollectionGranularity granularity) {
    }

    /** The counts the extension reports at the end (6.7). */
    public record FinishCounts(String stopReason, Integer httpStatus, int captchas, int requests, int queries, int pages,
                               int downloads, int skippedTooMany, String extensionVersion) {
    }

    private static final String RUN_COLUMNS = "r.id, r.accounting_firm_id, r.user_id, u.name AS user_name,"
            + " r.extension_version, r.phase, r.mode, r.run_type, r.status, r.stop_reason, r.http_status, r.requests,"
            + " r.granted, r.captchas, r.queries, r.pages, r.downloads, r.skipped_too_many, r.days_done, r.zips_accepted,"
            + " r.import_failures, r.import_totals, r.plan_items, r.started_at, r.heartbeat_at, r.finished_at";

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public StatePortalCollectorRepository(DataSource dataSource, PlatformTransactionManager transactionManager) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ runs

    /**
     * 6.5: the new active run of the firm. @return false = the firm already has an active run (the unique key on
     * {@code active_firm_id} lets one through, with two instances too)
     */
    public boolean insertRun(UUID id, UUID firmId, UUID userId, String version, String phase, String mode, String runType,
                             String planItems, LocalDateTime now) {
        try {
            jdbc.update("INSERT INTO state_portal_collection_runs (id, accounting_firm_id, active_firm_id, user_id,"
                            + " extension_version, phase, mode, run_type, status, plan_items, started_at, heartbeat_at)"
                            + " VALUES (:id, :firm, :firm, :user, :version, :phase, :mode, :type, 'STARTED', :plan, :now, :now)",
                    new MapSqlParameterSource().addValue("id", id.toString()).addValue("firm", firmId.toString())
                            .addValue("user", userId.toString()).addValue("version", version).addValue("phase", phase)
                            .addValue("mode", mode).addValue("type", runType).addValue("plan", planItems)
                            .addValue("now", Timestamp.valueOf(now)));
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /** The run inside the firm (another firm's run is never found). */
    public Optional<RunRow> findRun(UUID firmId, UUID runId) {
        List<RunRow> rows = jdbc.query("SELECT " + RUN_COLUMNS + " FROM state_portal_collection_runs r"
                        + " LEFT JOIN users u ON u.id = r.user_id WHERE r.id = :id AND r.accounting_firm_id = :firm",
                new MapSqlParameterSource("id", runId.toString()).addValue("firm", firmId.toString()), this::run);
        return rows.stream().findFirst();
    }

    public Optional<RunRow> activeRun(UUID firmId) {
        List<RunRow> rows = jdbc.query("SELECT " + RUN_COLUMNS + " FROM state_portal_collection_runs r"
                        + " LEFT JOIN users u ON u.id = r.user_id WHERE r.active_firm_id = :firm",
                new MapSqlParameterSource("firm", firmId.toString()), this::run);
        return rows.stream().findFirst();
    }

    /** 6.7: a run without heartbeat since {@code limit} becomes ABANDONED (idempotent); {@code firmId} null = every firm. */
    public int abandonStale(UUID firmId, LocalDateTime limit, LocalDateTime now) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("limit", Timestamp.valueOf(limit))
                .addValue("now", Timestamp.valueOf(now));
        String sql = "UPDATE state_portal_collection_runs SET status = 'ABANDONED', active_firm_id = NULL, finished_at = :now"
                + " WHERE status = 'STARTED' AND heartbeat_at < :limit";
        if (firmId != null) {
            sql += " AND accounting_firm_id = :firm";
            params.addValue("firm", firmId.toString());
        }
        return jdbc.update(sql, params);
    }

    /** The extension is alive: the heartbeat moves; @return false = the run is no longer active */
    public boolean heartbeat(UUID runId, LocalDateTime now) {
        return jdbc.update("UPDATE state_portal_collection_runs SET heartbeat_at = :now WHERE id = :id AND status = 'STARTED'",
                new MapSqlParameterSource("id", runId.toString()).addValue("now", Timestamp.valueOf(now))) == 1;
    }

    /** 6.6: the block granted and the requests used since the last call. */
    public void addQuota(UUID runId, int granted, int used, LocalDateTime now) {
        jdbc.update("UPDATE state_portal_collection_runs SET granted = granted + :granted, requests = requests + :used,"
                        + " quota_day_granted = CASE WHEN :granted = 0 THEN quota_day_granted"
                        + " WHEN quota_day = :day THEN quota_day_granted + :granted ELSE :granted END,"
                        + " quota_day = CASE WHEN :granted = 0 THEN quota_day ELSE :day END,"
                        + " heartbeat_at = :now WHERE id = :id",
                new MapSqlParameterSource("id", runId.toString()).addValue("granted", granted).addValue("used", used)
                        .addValue("now", Timestamp.valueOf(now)).addValue("day", Date.valueOf(now.toLocalDate())));
    }

    /** The day of the run's last granted block and how much was granted on it (null day = nothing granted). */
    public record QuotaDay(LocalDate day, int granted) {
    }

    public QuotaDay quotaDay(UUID runId) {
        return jdbc.query("SELECT quota_day, quota_day_granted FROM state_portal_collection_runs WHERE id = :id",
                new MapSqlParameterSource("id", runId.toString()), (rs, i) -> new QuotaDay(
                        rs.getDate("quota_day") == null ? null : rs.getDate("quota_day").toLocalDate(),
                        rs.getInt("quota_day_granted"))).stream().findFirst().orElse(new QuotaDay(null, 0));
    }

    public void addDaysDone(UUID runId, int days) {
        jdbc.update("UPDATE state_portal_collection_runs SET days_done = days_done + :days WHERE id = :id",
                new MapSqlParameterSource("id", runId.toString()).addValue("days", days));
    }

    /** 6.9: the counts of an import made with the run's header, merged by the caller under the row lock. */
    public void updateImport(UUID runId, java.util.function.UnaryOperator<String> merge, boolean accepted) {
        transactions.executeWithoutResult(status -> {
            List<String> current = jdbc.query("SELECT import_totals FROM state_portal_collection_runs WHERE id = :id FOR UPDATE",
                    new MapSqlParameterSource("id", runId.toString()), (rs, i) -> rs.getString(1));
            if (current.isEmpty()) {
                return;
            }
            jdbc.update("UPDATE state_portal_collection_runs SET import_totals = :totals,"
                            + (accepted ? " zips_accepted = zips_accepted + 1" : " import_failures = import_failures + 1")
                            + " WHERE id = :id",
                    new MapSqlParameterSource("id", runId.toString()).addValue("totals", merge.apply(current.get(0))));
        });
    }

    /** 6.7: FINISHED with the extension's counts; @return false = the run was not active any more */
    public boolean finish(UUID runId, FinishCounts counts, LocalDateTime now) {
        return jdbc.update("UPDATE state_portal_collection_runs SET status = 'FINISHED', active_firm_id = NULL,"
                        + " stop_reason = :reason, http_status = :http, captchas = :captchas,"
                        + " requests = GREATEST(requests, :requests), queries = :queries, pages = :pages,"
                        + " downloads = :downloads, skipped_too_many = :skipped,"
                        + " extension_version = COALESCE(:version, extension_version), finished_at = :now, heartbeat_at = :now"
                        + " WHERE id = :id AND status = 'STARTED'",
                new MapSqlParameterSource("id", runId.toString()).addValue("reason", counts.stopReason())
                        .addValue("http", counts.httpStatus()).addValue("captchas", counts.captchas())
                        .addValue("requests", counts.requests()).addValue("queries", counts.queries())
                        .addValue("pages", counts.pages()).addValue("downloads", counts.downloads())
                        .addValue("skipped", counts.skippedTooMany()).addValue("version", counts.extensionVersion())
                        .addValue("now", Timestamp.valueOf(now))) == 1;
    }

    /** History: newest first; {@code userId} not null = only that user's runs. */
    public List<RunRow> runs(UUID firmId, UUID userId, int page, int size) {
        MapSqlParameterSource params = new MapSqlParameterSource("firm", firmId.toString()).addValue("limit", size)
                .addValue("offset", page * size);
        String sql = "SELECT " + RUN_COLUMNS + " FROM state_portal_collection_runs r LEFT JOIN users u ON u.id = r.user_id"
                + " WHERE r.accounting_firm_id = :firm";
        if (userId != null) {
            sql += " AND r.user_id = :user";
            params.addValue("user", userId.toString());
        }
        return jdbc.query(sql + " ORDER BY r.started_at DESC, r.id LIMIT :limit OFFSET :offset", params, this::run);
    }

    public long countRuns(UUID firmId, UUID userId) {
        MapSqlParameterSource params = new MapSqlParameterSource("firm", firmId.toString());
        String sql = "SELECT COUNT(*) FROM state_portal_collection_runs WHERE accounting_firm_id = :firm";
        if (userId != null) {
            sql += " AND user_id = :user";
            params.addValue("user", userId.toString());
        }
        Long count = jdbc.queryForObject(sql, params, Long.class);
        return count == null ? 0 : count;
    }

    /** PES-RN-28: the end of the firm's last run with at least one day DONE or one ZIP accepted. */
    public Optional<LocalDateTime> lastProductiveRunAt(UUID firmId) {
        List<Timestamp> rows = jdbc.query("SELECT MAX(COALESCE(finished_at, heartbeat_at)) FROM state_portal_collection_runs"
                        + " WHERE accounting_firm_id = :firm AND (days_done > 0 OR zips_accepted > 0)",
                new MapSqlParameterSource("firm", firmId.toString()), (rs, i) -> rs.getTimestamp(1));
        return rows.stream().filter(java.util.Objects::nonNull).findFirst().map(Timestamp::toLocalDateTime);
    }

    // ------------------------------------------------------------------ daily quota

    public int usedOn(UUID firmId, LocalDate day) {
        List<Integer> rows = jdbc.query("SELECT requests FROM state_portal_collector_daily WHERE accounting_firm_id = :firm"
                        + " AND day = :day", new MapSqlParameterSource("firm", firmId.toString()).addValue("day", Date.valueOf(day)),
                (rs, i) -> rs.getInt(1));
        return rows.isEmpty() ? 0 : rows.get(0);
    }

    /**
     * PES-RN-19: reserves up to {@code wanted} requests of the firm's day, never above {@code max}: the day's row is
     * created when missing and locked while the grant is decided, so two instances (or two tabs) share the same ceiling.
     *
     * @return the granted requests (0 at the ceiling)
     */
    public int reserve(UUID firmId, LocalDate day, int wanted, int max) {
        if (wanted <= 0) {
            return 0;
        }
        Integer granted = transactions.execute(status -> {
            MapSqlParameterSource params = new MapSqlParameterSource("firm", firmId.toString()).addValue("day", Date.valueOf(day));
            jdbc.update("INSERT INTO state_portal_collector_daily (accounting_firm_id, day, requests) VALUES (:firm, :day, 0)"
                    + " ON DUPLICATE KEY UPDATE requests = requests", params);
            Integer used = jdbc.queryForObject("SELECT requests FROM state_portal_collector_daily WHERE accounting_firm_id = :firm"
                    + " AND day = :day FOR UPDATE", params, Integer.class);
            int give = Math.max(0, Math.min(wanted, max - (used == null ? 0 : used)));
            if (give > 0) {
                jdbc.update("UPDATE state_portal_collector_daily SET requests = requests + :give WHERE accounting_firm_id = :firm"
                        + " AND day = :day", params.addValue("give", give));
            }
            return give;
        });
        return granted == null ? 0 : granted;
    }

    /** 6.7: the rest of the last block goes back to the day it was granted on. */
    public void giveBack(UUID firmId, LocalDate day, int requests) {
        if (requests <= 0) {
            return;
        }
        jdbc.update("UPDATE state_portal_collector_daily SET requests = GREATEST(0, requests - :n)"
                        + " WHERE accounting_firm_id = :firm AND day = :day",
                new MapSqlParameterSource("firm", firmId.toString()).addValue("day", Date.valueOf(day)).addValue("n", requests));
    }

    // ------------------------------------------------------------------ days

    public List<DayRow> days(UUID firmId, LocalDate since) {
        return jdbc.query("SELECT company_id, model, day, status, granularity FROM state_portal_collection_days"
                        + " WHERE accounting_firm_id = :firm AND day >= :since",
                new MapSqlParameterSource("firm", firmId.toString()).addValue("since", Date.valueOf(since)), (rs, i) ->
                        new DayRow(UUID.fromString(rs.getString("company_id")), rs.getString("model"),
                                rs.getDate("day").toLocalDate(), CollectionDayStatus.valueOf(rs.getString("status")),
                                rs.getString("granularity") == null ? null
                                        : CollectionGranularity.valueOf(rs.getString("granularity"))));
    }

    /** 6.11: the cursor of each day of the range (idempotent upsert). */
    public void upsertDays(UUID firmId, UUID companyId, String model, List<LocalDate> days, CollectionDayStatus status,
                           CollectionGranularity granularity, Integer listed, UUID runId, LocalDateTime now) {
        List<MapSqlParameterSource> batch = new ArrayList<>();
        for (LocalDate day : days) {
            batch.add(new MapSqlParameterSource().addValue("company", companyId.toString()).addValue("model", model)
                    .addValue("day", Date.valueOf(day)).addValue("firm", firmId.toString()).addValue("status", status.name())
                    .addValue("granularity", granularity == null ? null : granularity.name()).addValue("listed", listed)
                    .addValue("run", runId.toString()).addValue("now", Timestamp.valueOf(now)));
        }
        jdbc.batchUpdate("INSERT INTO state_portal_collection_days (company_id, model, day, accounting_firm_id, status,"
                + " granularity, listed, run_id, updated_at) VALUES (:company, :model, :day, :firm, :status, :granularity,"
                + " :listed, :run, :now) ON DUPLICATE KEY UPDATE status = VALUES(status),"
                + " granularity = COALESCE(VALUES(granularity), granularity), listed = VALUES(listed), run_id = VALUES(run_id),"
                + " updated_at = VALUES(updated_at)", batch.toArray(new MapSqlParameterSource[0]));
    }

    private RunRow run(ResultSet rs, int i) throws SQLException {
        String user = rs.getString("user_id");
        Integer http = (Integer) rs.getObject("http_status", Integer.class);
        return new RunRow(UUID.fromString(rs.getString("id")), UUID.fromString(rs.getString("accounting_firm_id")),
                user == null ? null : UUID.fromString(user), rs.getString("user_name"), rs.getString("extension_version"),
                rs.getString("phase"), rs.getString("mode"), rs.getString("run_type"), rs.getString("status"),
                rs.getString("stop_reason"), http, rs.getInt("requests"), rs.getInt("granted"), rs.getInt("captchas"),
                rs.getInt("queries"), rs.getInt("pages"), rs.getInt("downloads"), rs.getInt("skipped_too_many"),
                rs.getInt("days_done"), rs.getInt("zips_accepted"), rs.getInt("import_failures"),
                rs.getString("import_totals"), rs.getString("plan_items"), time(rs.getTimestamp("started_at")),
                time(rs.getTimestamp("heartbeat_at")), time(rs.getTimestamp("finished_at")));
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
