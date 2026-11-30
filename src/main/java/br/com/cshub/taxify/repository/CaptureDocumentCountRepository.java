package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.IssuePeriod;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code fiscal_document_day_counts} and its state (spec 2026-11-30, CMP-RN-12): the notes counted per company, type, role and
 * SIEG day, a cache that the panel reads instead of counting the index. Plain SQL, parameterized. Instants of the state are on
 * the audit clock of the notes (the JVM's zone), so they compare with {@code last_modified_date}.
 */
@Repository
public class CaptureDocumentCountRepository {

    static final String NAME = "main";
    private static final String TYPES = "('NFE', 'NFCE', 'CTE', 'NFSE')";

    public record State(LocalDateTime builtAt, LocalDateTime fullAt) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public CaptureDocumentCountRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public Optional<State> state() {
        return jdbc.query("SELECT built_at, full_at FROM capture_count_state WHERE name = :name",
                new MapSqlParameterSource("name", NAME), (rs, i) -> new State(rs.getObject("built_at", LocalDateTime.class),
                        rs.getObject("full_at", LocalDateTime.class))).stream().findFirst();
    }

    public void saveState(LocalDateTime builtAt, LocalDateTime fullAt) {
        jdbc.update("INSERT INTO capture_count_state (name, built_at, full_at) VALUES (:name, :built, :full)"
                        + " ON DUPLICATE KEY UPDATE built_at = :built, full_at = :full",
                new MapSqlParameterSource("name", NAME).addValue("built", builtAt).addValue("full", fullAt));
    }

    /** The companies with a note written (inserted, changed or soft-deleted) at or after {@code since}: the audit index only. */
    public List<UUID> companiesModifiedSince(LocalDateTime since) {
        return jdbc.query("SELECT DISTINCT company_id FROM fiscal_documents WHERE last_modified_date >= :since",
                new MapSqlParameterSource("since", since), (rs, i) -> UUID.fromString(rs.getString("company_id")));
    }

    public List<UUID> allCompanies() {
        return jdbc.query("SELECT id FROM companies WHERE deleted = 0", new MapSqlParameterSource(),
                (rs, i) -> UUID.fromString(rs.getString("id")));
    }

    /**
     * Rebuilds the company's counts of the SIEG days from {@code fromDay} on, in one transaction - a reader sees the old rows or
     * the new ones, never half. At READ COMMITTED (the project's level): the {@code INSERT ... SELECT} reads without locking, so it
     * never waits for, nor blocks, the transactions that write notes. The count reads the covering index {@code idx_fd_company_type_issue_role}, no row. The SIEG day of
     * a note is its issue date moved by the offset between SIEG's UTC day and the notes' local time (-3 h in Recife).
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int rebuild(UUID companyId, LocalDate fromDay) {
        int shift = (int) Duration.between(fromDay.atStartOfDay(), IssuePeriod.siegStart(fromDay)).getSeconds();
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("company", companyId.toString())
                .addValue("from", fromDay).addValue("fromAt", IssuePeriod.siegStart(fromDay)).addValue("shift", shift);
        jdbc.update("DELETE FROM fiscal_document_day_counts WHERE company_id = :company AND sieg_day >= :from", params);
        return jdbc.update("INSERT INTO fiscal_document_day_counts (company_id, document_type, company_role, sieg_day, total)"
                + " SELECT company_id, document_type, company_role, DATE(DATE_SUB(issue_date, INTERVAL :shift SECOND)), COUNT(*)"
                + " FROM fiscal_documents WHERE company_id = :company AND document_type IN " + TYPES
                + " AND deleted = 0 AND issue_date >= :fromAt"
                + " GROUP BY company_id, document_type, company_role, DATE(DATE_SUB(issue_date, INTERVAL :shift SECOND))", params);
    }

    /** A company whose counters could not be rebuilt: tried again next run, counted live by the panel meanwhile. */
    public void markStale(UUID companyId, LocalDateTime at) {
        jdbc.update("INSERT INTO capture_count_stale (company_id, failed_at) VALUES (:company, :at) ON DUPLICATE KEY UPDATE failed_at = :at",
                new MapSqlParameterSource("company", companyId.toString()).addValue("at", at));
    }

    public void clearStale(UUID companyId) {
        jdbc.update("DELETE FROM capture_count_stale WHERE company_id = :company", new MapSqlParameterSource("company", companyId.toString()));
    }

    public List<UUID> staleCompanies() {
        return jdbc.query("SELECT company_id FROM capture_count_stale", new MapSqlParameterSource(),
                (rs, i) -> UUID.fromString(rs.getString("company_id")));
    }

    /** The days no panel looks at any more. */
    public int purgeBefore(LocalDate day) {
        return jdbc.update("DELETE FROM fiscal_document_day_counts WHERE sieg_day < :day", new MapSqlParameterSource("day", day));
    }
}
