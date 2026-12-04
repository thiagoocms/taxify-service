package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.capture.nsu.ParallelCountCheck;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The exit criterion of the NSU parallel (N2-RN-04 to 09): the day's rows of {@code nsu_parallel_checks} and the three
 * reads of a firm's run - C1, the NSU deliveries and the provider's counts - each one query for all the firm's
 * companies (no N+1), on {@code idx_fd_company_type_issue} and the unique key of {@code fiscal_document_sources}.
 * Counts only.
 */
@Repository
public class NsuParallelCheckRepository {

    /** One stored day. */
    public record CheckRow(String id, UUID firmId, LocalDate checkDate, String result, int onlyPeriod, int onlyPeriodNfe,
                           int onlyPeriodNfce, int onlyPeriodNfse, int countShortfall, int countShortfallNfe,
                           int countShortfallNfce, int countsMissing, int cteCountDiff, int periodEventsFound,
                           boolean streamHealthy, BigDecimal upToDateRatio, int pendingReadFailures, String failingChecks) {
    }

    /** A day the platform asked for (N2-RN-09, {@code parallel-check/run}). */
    public record Queued(String id, UUID firmId, LocalDate checkDate) {
    }

    private static final String PERIOD_OLD = "EXISTS (SELECT 1 FROM fiscal_document_sources p WHERE p.document_id = d.id"
            + " AND p.source = 'SIEG' AND p.retrieval_mode = 'PERIOD' AND p.first_seen_at < :cut)";
    private static final String NSU = "EXISTS (SELECT 1 FROM fiscal_document_sources n WHERE n.document_id = d.id"
            + " AND n.source = 'SIEG' AND n.retrieval_mode = 'NSU')";
    private static final String SIDE = "CASE WHEN d.company_role = 'ISSUER' THEN 'ISSUED' ELSE 'RECEIVED' END";
    private static final String COLUMNS = "id, firm_id, check_date, result, only_period, only_period_nfe, only_period_nfce,"
            + " only_period_nfse, count_shortfall, count_shortfall_nfe, count_shortfall_nfce, counts_missing, cte_count_diff,"
            + " period_events_found, stream_healthy, up_to_date_ratio, pending_read_failures, failing_checks";

    private final NamedParameterJdbcTemplate jdbc;

    public NsuParallelCheckRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /**
     * C1 (N2-RN-04): documents of the window with the SIEG/PERIOD origin seen before {@code cut} and no SIEG/NSU origin,
     * by type. A company created after {@code nsuOnSince} leaves out what it issued or received before it was created
     * (that comes by the {@code NEW_COMPANY} task, NSU-RN-13).
     */
    public Map<String, Integer> onlyPeriodByType(Collection<UUID> companyIds, LocalDateTime from, LocalDateTime to,
                                                 LocalDateTime cut, LocalDate nsuOnSince) {
        Map<String, Integer> result = new HashMap<>();
        if (companyIds.isEmpty()) {
            return result;
        }
        // groups of at most 40 companies (incident of 04/12, FiscalDocumentReads), the counts summed by type
        for (List<UUID> batch : FiscalDocumentReads.batches(companyIds)) {
            jdbc.query("SELECT d.document_type, COUNT(*) AS total FROM fiscal_documents d JOIN companies c ON c.id = d.company_id"
                            + " WHERE d.company_id IN (:ids) AND d.document_type IN ('NFE', 'NFCE', 'NFSE') AND d.deleted = 0"
                            + " AND d.issue_date >= :from AND d.issue_date < :to"
                            + " AND NOT (c.created_date IS NOT NULL AND DATE(c.created_date) > :since AND d.issue_date < DATE(c.created_date))"
                            + " AND " + PERIOD_OLD + " AND NOT " + NSU + " GROUP BY d.document_type",
                    window(batch, from, to).addValue("cut", Timestamp.valueOf(cut)).addValue("since", Date.valueOf(nsuOnSince)),
                    rs -> {
                        result.merge(rs.getString("document_type"), rs.getInt("total"), Integer::sum);
                    });
        }
        return result;
    }

    /** What the NSU delivered (SIEG/NSU origin) by company, type, side and month of issue - NF-e, NFC-e and CT-e. */
    public Map<ParallelCountCheck.DeliveredKey, Integer> deliveredByNsu(Collection<UUID> companyIds, LocalDateTime from,
                                                                       LocalDateTime to) {
        Map<ParallelCountCheck.DeliveredKey, Integer> result = new HashMap<>();
        if (companyIds.isEmpty()) {
            return result;
        }
        for (List<UUID> batch : FiscalDocumentReads.batches(companyIds)) {
            jdbc.query("SELECT d.company_id, d.document_type, " + SIDE + " AS side, DATE_FORMAT(d.issue_date, '%Y-%m') AS month,"
                            + " COUNT(*) AS total FROM fiscal_documents d WHERE d.company_id IN (:ids)"
                            + " AND d.document_type IN ('NFE', 'NFCE', 'CTE') AND d.deleted = 0 AND d.issue_date >= :from"
                            + " AND d.issue_date < :to AND " + NSU + " GROUP BY d.company_id, d.document_type, " + SIDE + ", month",
                    window(batch, from, to), rs -> {
                        result.put(new ParallelCountCheck.DeliveredKey(UUID.fromString(rs.getString("company_id")),
                                rs.getString("document_type"), rs.getString("side"), YearMonth.parse(rs.getString("month"))),
                                rs.getInt("total"));
                    });
        }
        return result;
    }

    /** The SIEG counts (NF-e, NFC-e, CT-e) of the companies in the months, with the provider's total. */
    public List<ParallelCountCheck.Count> providerCounts(Collection<UUID> companyIds, Collection<YearMonth> months) {
        if (companyIds.isEmpty() || months.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT company_id, document_type, side, period_month, provider_total, known_gap, provider_counted_at"
                        + " FROM capture_period_counts WHERE company_id IN (:ids) AND channel = 'SIEG'"
                        + " AND document_type IN ('NFE', 'NFCE', 'CTE') AND period_month IN (:months) AND deleted = 0"
                        + " AND provider_total IS NOT NULL",
                new MapSqlParameterSource().addValue("ids", companyIds.stream().map(UUID::toString).toList())
                        .addValue("months", months.stream().map(YearMonth::toString).toList()),
                (rs, i) -> new ParallelCountCheck.Count(UUID.fromString(rs.getString("company_id")), rs.getString("document_type"),
                        rs.getString("side"), YearMonth.parse(rs.getString("period_month")), rs.getInt("provider_total"),
                        (Integer) rs.getObject("known_gap", Integer.class),
                        rs.getTimestamp("provider_counted_at") == null ? null : rs.getTimestamp("provider_counted_at").toLocalDateTime()));
    }

    /** The day's row, replaced when it exists (N2-RN-09: running again the same day replaces it). */
    public void upsert(CheckRow row, String actor, LocalDateTime now) {
        jdbc.update("INSERT INTO nsu_parallel_checks (" + COLUMNS + ", created_by, created_date) VALUES (:id, :firm, :date,"
                        + " :result, :onlyPeriod, :onlyPeriodNfe, :onlyPeriodNfce, :onlyPeriodNfse, :shortfall, :shortfallNfe,"
                        + " :shortfallNfce, :missing, :cteDiff, :events, :healthy, :ratio, :readFailures, :failing, :actor, :now)"
                        + " ON DUPLICATE KEY UPDATE result = :result, only_period = :onlyPeriod, only_period_nfe = :onlyPeriodNfe,"
                        + " only_period_nfce = :onlyPeriodNfce, only_period_nfse = :onlyPeriodNfse, count_shortfall = :shortfall,"
                        + " count_shortfall_nfe = :shortfallNfe, count_shortfall_nfce = :shortfallNfce, counts_missing = :missing,"
                        + " cte_count_diff = :cteDiff, period_events_found = :events, stream_healthy = :healthy,"
                        + " up_to_date_ratio = :ratio, pending_read_failures = :readFailures, failing_checks = :failing,"
                        + " last_modified_by = :actor, last_modified_date = :now",
                new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString()).addValue("firm", row.firmId().toString())
                        .addValue("date", Date.valueOf(row.checkDate())).addValue("result", row.result())
                        .addValue("onlyPeriod", row.onlyPeriod()).addValue("onlyPeriodNfe", row.onlyPeriodNfe())
                        .addValue("onlyPeriodNfce", row.onlyPeriodNfce()).addValue("onlyPeriodNfse", row.onlyPeriodNfse())
                        .addValue("shortfall", row.countShortfall()).addValue("shortfallNfe", row.countShortfallNfe())
                        .addValue("shortfallNfce", row.countShortfallNfce()).addValue("missing", row.countsMissing())
                        .addValue("cteDiff", row.cteCountDiff()).addValue("events", row.periodEventsFound())
                        .addValue("healthy", row.streamHealthy()).addValue("ratio", row.upToDateRatio())
                        .addValue("readFailures", row.pendingReadFailures()).addValue("failing", row.failingChecks())
                        .addValue("actor", actor).addValue("now", Timestamp.valueOf(now)));
    }

    /** The firm's days from {@code from} on, newest first. */
    public List<CheckRow> findSince(UUID firmId, LocalDate from) {
        return jdbc.query("SELECT " + COLUMNS + " FROM nsu_parallel_checks WHERE firm_id = :firm AND check_date >= :from"
                        + " ORDER BY check_date DESC",
                new MapSqlParameterSource().addValue("firm", firmId.toString()).addValue("from", Date.valueOf(from)), MAPPER);
    }

    /** The days of many firms from {@code from} on, newest first (one query - the platform's list per firm). */
    public List<CheckRow> findSinceOfFirms(Collection<UUID> firmIds, LocalDate from) {
        if (firmIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM nsu_parallel_checks WHERE firm_id IN (:firms) AND check_date >= :from"
                        + " ORDER BY check_date DESC",
                new MapSqlParameterSource().addValue("firms", firmIds.stream().map(UUID::toString).toList())
                        .addValue("from", Date.valueOf(from)), MAPPER);
    }

    /**
     * N2-RN-09: the platform asks for the firm's run of the day; the minute routine does it. The request is kept apart
     * ({@code run_requested_at}): a day already evaluated keeps its result until the new run replaces it; a day without
     * a row gets one {@code QUEUED} (no result yet).
     */
    public void queue(UUID firmId, LocalDate day, String actor, LocalDateTime now) {
        jdbc.update("INSERT INTO nsu_parallel_checks (id, firm_id, check_date, result, run_requested_at, created_by, created_date)"
                        + " VALUES (:id, :firm, :date, 'QUEUED', :now, :actor, :now)"
                        + " ON DUPLICATE KEY UPDATE run_requested_at = :now, last_modified_by = :actor, last_modified_date = :now",
                new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString()).addValue("firm", firmId.toString())
                        .addValue("date", Date.valueOf(day)).addValue("actor", actor).addValue("now", Timestamp.valueOf(now)));
    }

    /** The requests not taken, or taken before {@code staleBefore} by an instance that never finished them. */
    public List<Queued> findQueued(LocalDateTime staleBefore) {
        return jdbc.query("SELECT id, firm_id, check_date FROM nsu_parallel_checks WHERE run_requested_at IS NOT NULL"
                        + " AND (run_claimed_at IS NULL OR run_claimed_at < :stale)",
                new MapSqlParameterSource().addValue("stale", Timestamp.valueOf(staleBefore)),
                (rs, i) -> new Queued(rs.getString("id"), UUID.fromString(rs.getString("firm_id")),
                        rs.getDate("check_date").toLocalDate()));
    }

    /** Takes a request for this instance (the same stale rule): 1 = this one runs it, 0 = another instance took it. */
    public int claim(String id, LocalDateTime now, LocalDateTime staleBefore) {
        return jdbc.update("UPDATE nsu_parallel_checks SET run_claimed_at = :now WHERE id = :id AND run_requested_at IS NOT NULL"
                        + " AND (run_claimed_at IS NULL OR run_claimed_at < :stale)",
                new MapSqlParameterSource().addValue("id", id).addValue("now", Timestamp.valueOf(now))
                        .addValue("stale", Timestamp.valueOf(staleBefore)));
    }

    /**
     * The request is over (done, refused or failed): it leaves the row; a row that never got a result ({@code QUEUED})
     * goes away, a day already evaluated keeps its result.
     */
    public void finishRequest(String id) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("id", id);
        jdbc.update("DELETE FROM nsu_parallel_checks WHERE id = :id AND result = 'QUEUED'", params);
        jdbc.update("UPDATE nsu_parallel_checks SET run_requested_at = NULL, run_claimed_at = NULL WHERE id = :id", params);
    }

    /** Retention (400 days). */
    public int purgeBefore(LocalDate before) {
        return jdbc.update("DELETE FROM nsu_parallel_checks WHERE check_date < :before",
                new MapSqlParameterSource().addValue("before", Date.valueOf(before)));
    }

    private static MapSqlParameterSource window(Collection<UUID> companyIds, LocalDateTime from, LocalDateTime to) {
        return new MapSqlParameterSource().addValue("ids", companyIds.stream().map(UUID::toString).toList())
                .addValue("from", Timestamp.valueOf(from)).addValue("to", Timestamp.valueOf(to));
    }

    private static final RowMapper<CheckRow> MAPPER = (rs, i) -> new CheckRow(rs.getString("id"),
            UUID.fromString(rs.getString("firm_id")), rs.getDate("check_date").toLocalDate(), rs.getString("result"),
            rs.getInt("only_period"), rs.getInt("only_period_nfe"), rs.getInt("only_period_nfce"), rs.getInt("only_period_nfse"),
            rs.getInt("count_shortfall"), rs.getInt("count_shortfall_nfe"), rs.getInt("count_shortfall_nfce"),
            rs.getInt("counts_missing"), rs.getInt("cte_count_diff"), rs.getInt("period_events_found"),
            rs.getBoolean("stream_healthy"), rs.getBigDecimal("up_to_date_ratio"), rs.getInt("pending_read_failures"),
            rs.getString("failing_checks"));
}
