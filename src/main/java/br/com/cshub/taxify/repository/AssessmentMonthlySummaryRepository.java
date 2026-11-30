package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.enumerated.FiscalDirection;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The monthly summary of the period assessment (V91_21): per company and month, the sums the Apuração used to compute
 * from every note of 13 months on each request. All reads and writes parametrized; the rebuilds are
 * {@code INSERT ... SELECT} inside MySQL (nothing of the notes comes to the application).
 * <ul>
 *   <li>{@code assessment_month_cfop_totals} (company, period, direction, CFOP): sum of the item values - the input of
 *       the revenue by CFOP ({@code sumByCompanyMonthAndCfop});</li>
 *   <li>{@code assessment_month_totals} (company, period, direction): non-canceled NF-e/NFC-e, the NFC-e among them and
 *       the IBS/CBS of the items with the group ({@code countOutboundByCompany}, {@code nfceMonthsByCompany},
 *       {@code firstOutboundByCompany}, {@code sumIbsCbsByCompanyAndDirection});</li>
 *   <li>{@code assessment_summary_changes}: a (company, month) whose notes changed after the summary was built -
 *       {@link #FULL_PERIOD} = the whole company; append-only, the rebuild deletes the ids it saw;</li>
 *   <li>{@code assessment_summary_companies}: the companies whose summary was built in full at least once.</li>
 * </ul>
 * The filters are the ones of the queries they replace: notes not deleted, not canceled, with a direction and an
 * issue date; the CFOP is the item's own ({@code fiscal_document_items.cfop}), an empty one stored as {@code ''}.
 */
@Repository
public class AssessmentMonthlySummaryRepository {

    /** The period of a "rebuild the whole company" change. */
    public static final LocalDate FULL_PERIOD = LocalDate.of(1000, 1, 1);
    private static final LocalDateTime ALL_FROM = LocalDateTime.of(1000, 1, 1, 0, 0);
    private static final LocalDateTime ALL_TO = LocalDateTime.of(9999, 12, 1, 0, 0);

    private static final String PERIOD = "DATE_FORMAT(d.issue_date, '%Y-%m-01')";
    private static final String NOTES = " d.company_id = :companyId AND d.deleted = 0 AND d.direction IS NOT NULL"
            + " AND d.status <> 'CANCELED' AND d.issue_date >= :from AND d.issue_date < :to";

    private static final String INSERT_CFOP_TOTALS = "INSERT INTO assessment_month_cfop_totals"
            + " (company_id, period, direction, cfop, item_amount)"
            + " SELECT d.company_id, " + PERIOD + ", d.direction, COALESCE(i.cfop, ''), COALESCE(SUM(i.total_amount), 0)"
            + " FROM fiscal_documents d JOIN fiscal_document_items i ON i.document_id = d.id"
            + " WHERE d.document_type IN ('NFE', 'NFCE') AND" + NOTES
            + " GROUP BY d.company_id, " + PERIOD + ", d.direction, COALESCE(i.cfop, '')";

    private static final String INSERT_DOCUMENT_TOTALS = "INSERT INTO assessment_month_totals"
            + " (company_id, period, direction, goods_documents, nfce_documents, pending_reviews, ibs_cbs_documents, ibs_amount,"
            + " cbs_amount)"
            + " SELECT d.company_id, " + PERIOD + ", d.direction, COUNT(*),"
            + " SUM(CASE WHEN d.document_type = 'NFCE' THEN 1 ELSE 0 END),"
            + " SUM(CASE WHEN d.direction = 'INBOUND' AND (d.review_status IS NULL OR d.review_status = 'PENDING') THEN 1 ELSE 0 END),"
            + " 0, 0, 0"
            + " FROM fiscal_documents d WHERE d.document_type IN ('NFE', 'NFCE') AND" + NOTES
            + " GROUP BY d.company_id, " + PERIOD + ", d.direction";

    private static final String UPSERT_IBS_CBS = "INSERT INTO assessment_month_totals"
            + " (company_id, period, direction, goods_documents, nfce_documents, ibs_cbs_documents, ibs_amount, cbs_amount)"
            + " SELECT d.company_id, " + PERIOD + ", d.direction, 0, 0, COUNT(DISTINCT d.id),"
            + " COALESCE(SUM(COALESCE(i.ibs_amount, COALESCE(i.ibs_state_amount, 0) + COALESCE(i.ibs_city_amount, 0))), 0),"
            + " COALESCE(SUM(i.cbs_amount), 0)"
            + " FROM fiscal_documents d JOIN fiscal_document_items i ON i.document_id = d.id"
            + " WHERE d.document_type IN ('NFE', 'NFCE') AND i.ibs_cbs_cst IS NOT NULL AND" + NOTES
            + " GROUP BY d.company_id, " + PERIOD + ", d.direction"
            + " ON DUPLICATE KEY UPDATE ibs_cbs_documents = VALUES(ibs_cbs_documents), ibs_amount = VALUES(ibs_amount),"
            + " cbs_amount = VALUES(cbs_amount)";

    private final NamedParameterJdbcTemplate jdbc;

    public AssessmentMonthlySummaryRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    // ------------------------------------------------------------------ rows

    public record CfopRow(UUID companyId, YearMonth month, FiscalDirection direction, String cfop, BigDecimal itemAmount) {
    }

    public record TotalsRow(UUID companyId, YearMonth month, FiscalDirection direction, long goodsDocuments, long nfceDocuments,
                            long ibsCbsDocuments, BigDecimal ibsAmount, BigDecimal cbsAmount, long pendingReviews) {
    }

    public record Change(long id, UUID companyId, LocalDate period) {

        public boolean wholeCompany() {
            return FULL_PERIOD.equals(period);
        }
    }

    public record FirstSale(UUID companyId, YearMonth month) {
    }

    // ------------------------------------------------------------------ reads

    public List<CfopRow> cfopTotals(Collection<UUID> companyIds, YearMonth first, YearMonth last) {
        return companyIds.isEmpty() ? List.of() : jdbc.query("SELECT company_id, period, direction, cfop, item_amount FROM assessment_month_cfop_totals"
                        + " WHERE company_id IN (:ids) AND period >= :first AND period <= :last",
                range(companyIds, first, last),
                (rs, n) -> new CfopRow(UUID.fromString(rs.getString(1)), YearMonth.from(rs.getObject(2, LocalDate.class)),
                        FiscalDirection.valueOf(rs.getString(3)), emptyToNull(rs.getString(4)), rs.getBigDecimal(5)));
    }

    public List<TotalsRow> totals(Collection<UUID> companyIds, YearMonth first, YearMonth last) {
        return companyIds.isEmpty() ? List.of() : jdbc.query("SELECT company_id, period, direction, goods_documents, nfce_documents, ibs_cbs_documents, ibs_amount,"
                        + " cbs_amount, pending_reviews FROM assessment_month_totals WHERE company_id IN (:ids) AND period >= :first"
                        + " AND period <= :last",
                range(companyIds, first, last),
                (rs, n) -> new TotalsRow(UUID.fromString(rs.getString(1)), YearMonth.from(rs.getObject(2, LocalDate.class)),
                        FiscalDirection.valueOf(rs.getString(3)), rs.getLong(4), rs.getLong(5), rs.getLong(6),
                        rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getLong(9)));
    }

    /** Inbound notes of the month still to be reviewed, of the companies that have any. */
    public Map<UUID, Long> pendingReviews(Collection<UUID> companyIds, YearMonth month) {
        Map<UUID, Long> pending = new HashMap<>();
        if (companyIds.isEmpty()) {
            return pending;
        }
        jdbc.query("SELECT company_id, pending_reviews FROM assessment_month_totals WHERE company_id IN (:ids) AND period = :period"
                        + " AND direction = 'INBOUND' AND pending_reviews > 0",
                new MapSqlParameterSource("ids", strings(companyIds)).addValue("period", month.atDay(1)),
                rs -> {
                    pending.put(UUID.fromString(rs.getString(1)), rs.getLong(2));
                });
        return pending;
    }

    /** Month of the first non-canceled outbound NF-e/NFC-e of each company that has one. */
    public List<FirstSale> firstSales(Collection<UUID> companyIds) {
        return companyIds.isEmpty() ? List.of() : jdbc.query("SELECT company_id, MIN(period) FROM assessment_month_totals WHERE company_id IN (:ids)"
                        + " AND direction = 'OUTBOUND' AND goods_documents > 0 GROUP BY company_id",
                new MapSqlParameterSource("ids", strings(companyIds)),
                (rs, n) -> new FirstSale(UUID.fromString(rs.getString(1)), YearMonth.from(rs.getObject(2, LocalDate.class))));
    }

    /** Of these companies, the ones whose summary was built in full. */
    public List<UUID> builtCompanies(Collection<UUID> companyIds) {
        return companyIds.isEmpty() ? List.of() : jdbc.query("SELECT company_id FROM assessment_summary_companies WHERE company_id IN (:ids)",
                new MapSqlParameterSource("ids", strings(companyIds)), (rs, n) -> UUID.fromString(rs.getString(1)));
    }

    /** The changes not yet applied of these companies. */
    public List<Change> changes(Collection<UUID> companyIds) {
        return companyIds.isEmpty() ? List.of() : jdbc.query("SELECT id, company_id, period FROM assessment_summary_changes WHERE company_id IN (:ids)",
                new MapSqlParameterSource("ids", strings(companyIds)),
                (rs, n) -> new Change(rs.getLong(1), UUID.fromString(rs.getString(2)), rs.getObject(3, LocalDate.class)));
    }

    /** Companies with changes to apply, and companies (not deleted) never built - what the maintenance routine does. */
    public List<UUID> companiesToRefresh(int limit) {
        return jdbc.query("SELECT company_id FROM (SELECT DISTINCT company_id FROM assessment_summary_changes"
                        + " UNION SELECT c.id FROM companies c LEFT JOIN assessment_summary_companies s ON s.company_id = c.id"
                        + " WHERE s.company_id IS NULL AND c.deleted = 0) pending LIMIT :limit",
                new MapSqlParameterSource("limit", limit), (rs, n) -> UUID.fromString(rs.getString(1)));
    }

    public List<UUID> allBuiltCompanies() {
        return jdbc.query("SELECT company_id FROM assessment_summary_companies ORDER BY company_id",
                new MapSqlParameterSource(), (rs, n) -> UUID.fromString(rs.getString(1)));
    }

    /** Per company, month and direction, the notes' counts the summary keeps - from the covering index only. */
    public record DocumentCounts(UUID companyId, YearMonth month, FiscalDirection direction, long goodsDocuments,
                                 long nfceDocuments, long pendingReviews) {
    }

    /**
     * The counts of [first, last] read from the notes (index {@code idx_fd_company_issue_cover}: company, issue date,
     * type, direction, status, deleted, review - no row of the table is read). The nightly check.
     */
    public List<DocumentCounts> documentCounts(Collection<UUID> companyIds, YearMonth first, YearMonth last) {
        if (companyIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT d.company_id, " + PERIOD + ", d.direction, COUNT(*),"
                        + " SUM(CASE WHEN d.document_type = 'NFCE' THEN 1 ELSE 0 END),"
                        + " SUM(CASE WHEN d.direction = 'INBOUND' AND (d.review_status IS NULL OR d.review_status = 'PENDING')"
                        + " THEN 1 ELSE 0 END)"
                        + " FROM fiscal_documents d WHERE d.company_id IN (:ids) AND d.document_type IN ('NFE', 'NFCE')"
                        + " AND d.deleted = 0 AND d.direction IS NOT NULL AND d.status <> 'CANCELED'"
                        + " AND d.issue_date >= :from AND d.issue_date < :to"
                        + " GROUP BY d.company_id, " + PERIOD + ", d.direction",
                new MapSqlParameterSource("ids", strings(companyIds))
                        .addValue("from", first.atDay(1).atStartOfDay()).addValue("to", last.plusMonths(1).atDay(1).atStartOfDay()),
                (rs, n) -> new DocumentCounts(UUID.fromString(rs.getString(1)), YearMonth.from(LocalDate.parse(rs.getString(2))),
                        FiscalDirection.valueOf(rs.getString(3)), rs.getLong(4), rs.getLong(5), rs.getLong(6)));
    }

    /** Built companies with a note written (inserted or updated - the audit date) at or after {@code since}. */
    public List<UUID> builtCompaniesWrittenSince(LocalDateTime since) {
        return jdbc.query("SELECT DISTINCT s.company_id FROM fiscal_documents d"
                        + " JOIN assessment_summary_companies s ON s.company_id = d.company_id WHERE d.last_modified_date >= :since",
                new MapSqlParameterSource("since", since), (rs, n) -> UUID.fromString(rs.getString(1)));
    }

    public Optional<LocalDateTime> lastHeartbeat() {
        List<LocalDateTime> beats = jdbc.query("SELECT beat_at FROM assessment_summary_state WHERE name = 'heartbeat'",
                new MapSqlParameterSource(), (rs, n) -> rs.getObject(1, LocalDateTime.class));
        return beats.stream().findFirst();
    }

    public void heartbeat(LocalDateTime at) {
        jdbc.update("INSERT INTO assessment_summary_state (name, beat_at) VALUES ('heartbeat', :at)"
                + " ON DUPLICATE KEY UPDATE beat_at = GREATEST(beat_at, VALUES(beat_at))", new MapSqlParameterSource("at", at));
    }

    /** Records changes outside a writing transaction (the watch, the nightly check, the runbook's procedure). */
    public void recordChanges(Collection<CompanyMonth> changes, LocalDateTime at) {
        if (changes.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("INSERT INTO assessment_summary_changes (company_id, period, created_at) VALUES (:companyId, :period, :at)",
                changes.stream().map(change -> new MapSqlParameterSource("companyId", change.companyId().toString())
                        .addValue("period", change.period()).addValue("at", at)).toArray(MapSqlParameterSource[]::new));
    }

    // ------------------------------------------------------------------ writes (inside the caller's transaction)

    /** Recomputes the months of [first, last] of the company from its notes. */
    public void rebuild(UUID companyId, YearMonth first, YearMonth last) {
        rebuild(companyId, first.atDay(1).atStartOfDay(), last.plusMonths(1).atDay(1).atStartOfDay());
    }

    /** Recomputes every month of the company and marks it built. */
    public void rebuildCompany(UUID companyId, LocalDateTime builtAt) {
        rebuild(companyId, ALL_FROM, ALL_TO);
        jdbc.update("INSERT INTO assessment_summary_companies (company_id, built_at) VALUES (:companyId, :at)"
                        + " ON DUPLICATE KEY UPDATE built_at = VALUES(built_at)",
                new MapSqlParameterSource("companyId", companyId.toString()).addValue("at", builtAt));
    }

    private void rebuild(UUID companyId, LocalDateTime from, LocalDateTime to) {
        MapSqlParameterSource params = new MapSqlParameterSource("companyId", companyId.toString())
                .addValue("from", from).addValue("to", to)
                .addValue("firstPeriod", from.toLocalDate()).addValue("endPeriod", to.toLocalDate());
        String periods = " WHERE company_id = :companyId AND period >= :firstPeriod AND period < :endPeriod";
        jdbc.update("DELETE FROM assessment_month_cfop_totals" + periods, params);
        jdbc.update("DELETE FROM assessment_month_totals" + periods, params);
        jdbc.update(INSERT_CFOP_TOTALS, params);
        jdbc.update(INSERT_DOCUMENT_TOTALS, params);
        jdbc.update(UPSERT_IBS_CBS, params);
    }

    public void deleteChanges(Collection<Long> ids) {
        if (!ids.isEmpty()) {
            jdbc.update("DELETE FROM assessment_summary_changes WHERE id IN (:ids)", new MapSqlParameterSource("ids", ids));
        }
    }

    public Long getLock(String name, int seconds) {
        return jdbc.queryForObject("SELECT GET_LOCK(:name, :seconds)",
                new MapSqlParameterSource("name", name).addValue("seconds", seconds), Long.class);
    }

    public void releaseLock(String name) {
        jdbc.queryForObject("SELECT RELEASE_LOCK(:name)", new MapSqlParameterSource("name", name), Long.class);
    }

    // ------------------------------------------------------------------ on the connection of a writing transaction

    /** Slice of note ids per lookup of {@link #monthsOfDocuments}. */
    static final int DOCUMENT_SLICE = 500;

    /**
     * The (company, first day of the month) of these notes, read on the writing transaction's own connection (it sees
     * the notes it has just written). Notes without an issue date have no month.
     */
    public static Set<CompanyMonth> monthsOfDocuments(Connection connection, Collection<UUID> documentIds) throws SQLException {
        Set<CompanyMonth> months = new HashSet<>();
        List<UUID> ids = List.copyOf(documentIds);
        for (int from = 0; from < ids.size(); from += DOCUMENT_SLICE) {
            List<UUID> slice = ids.subList(from, Math.min(from + DOCUMENT_SLICE, ids.size()));
            String marks = String.join(", ", Collections.nCopies(slice.size(), "?"));
            try (PreparedStatement statement = connection.prepareStatement("SELECT DISTINCT company_id, "
                    + "DATE_FORMAT(issue_date, '%Y-%m-01') FROM fiscal_documents WHERE issue_date IS NOT NULL AND id IN (" + marks + ")")) {
                for (int i = 0; i < slice.size(); i++) {
                    statement.setString(i + 1, slice.get(i).toString());
                }
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        months.add(new CompanyMonth(UUID.fromString(rs.getString(1)), LocalDate.parse(rs.getString(2))));
                    }
                }
            }
        }
        return months;
    }

    /** A (company, month) whose notes changed; {@link #FULL_PERIOD} = every month of the company. */
    public record CompanyMonth(UUID companyId, LocalDate period) {
    }

    /** Records the changes - in the writing transaction, so they commit (or roll back) with the notes. */
    public static void insertChanges(Connection connection, Collection<CompanyMonth> changes, LocalDateTime at) throws SQLException {
        if (changes.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO assessment_summary_changes (company_id, period, created_at) VALUES (?, ?, ?)")) {
            for (CompanyMonth change : changes) {
                statement.setString(1, change.companyId().toString());
                statement.setObject(2, change.period());
                statement.setObject(3, at);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    /** A company just created has no note yet: its summary is complete (empty) from the start. */
    public static void insertBuiltCompanies(Connection connection, Collection<UUID> companyIds, LocalDateTime at) throws SQLException {
        if (companyIds.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT IGNORE INTO assessment_summary_companies (company_id, built_at) VALUES (?, ?)")) {
            for (UUID companyId : companyIds) {
                statement.setString(1, companyId.toString());
                statement.setObject(2, at);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static MapSqlParameterSource range(Collection<UUID> companyIds, YearMonth first, YearMonth last) {
        return new MapSqlParameterSource("ids", strings(companyIds))
                .addValue("first", first.atDay(1)).addValue("last", last.atDay(1));
    }

    private static List<String> strings(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).toList();
    }

    private static String emptyToNull(String cfop) {
        return cfop == null || cfop.isEmpty() ? null : cfop;
    }
}
