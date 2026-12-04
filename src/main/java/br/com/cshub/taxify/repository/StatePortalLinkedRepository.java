package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The linked list of the firm (spec 2026-12-04, PES-RN-22): {@code state_portal_linked_sync} (the last read and the
 * reservation between instances) and {@code state_portal_linked_companies} (only the match with the firm's companies).
 */
@Repository
public class StatePortalLinkedRepository {

    public record SyncRow(UUID firmId, LocalDateTime readAt, LocalDateTime attemptedAt, String status, String lastErrorCode,
                          int matchedCount, int unmatchedCount) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public StatePortalLinkedRepository(DataSource dataSource, PlatformTransactionManager transactionManager) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
    }

    public Optional<SyncRow> sync(UUID firmId) {
        return jdbc.query("SELECT accounting_firm_id, read_at, attempted_at, status, last_error_code, matched_count,"
                        + " unmatched_count FROM state_portal_linked_sync WHERE accounting_firm_id = :firm",
                new MapSqlParameterSource("firm", firmId.toString()), (rs, i) -> new SyncRow(firmId,
                        time(rs.getTimestamp("read_at")), time(rs.getTimestamp("attempted_at")), rs.getString("status"),
                        rs.getString("last_error_code"), rs.getInt("matched_count"), rs.getInt("unmatched_count")))
                .stream().findFirst();
    }

    public Set<UUID> linkedCompanies(UUID firmId) {
        Set<UUID> result = new HashSet<>();
        jdbc.query("SELECT company_id FROM state_portal_linked_companies WHERE accounting_firm_id = :firm",
                new MapSqlParameterSource("firm", firmId.toString()), rs -> {
                    result.add(UUID.fromString(rs.getString(1)));
                });
        return result;
    }

    /** The attempt starts (the 1 h between reads counts from here). */
    public void markAttempt(UUID firmId, LocalDateTime now) {
        jdbc.update("UPDATE state_portal_linked_sync SET attempted_at = :now WHERE accounting_firm_id = :firm",
                new MapSqlParameterSource("firm", firmId.toString()).addValue("now", Timestamp.valueOf(now)));
    }

    /** A successful read: the list is replaced in one transaction, with the counts. */
    public void saveSuccess(UUID firmId, Collection<UUID> matched, int unmatched, LocalDateTime now) {
        transactions.executeWithoutResult(status -> {
            MapSqlParameterSource firm = new MapSqlParameterSource("firm", firmId.toString());
            jdbc.update("DELETE FROM state_portal_linked_companies WHERE accounting_firm_id = :firm", firm);
            List<MapSqlParameterSource> rows = new ArrayList<>();
            for (UUID companyId : matched) {
                rows.add(new MapSqlParameterSource("firm", firmId.toString()).addValue("company", companyId.toString())
                        .addValue("now", Timestamp.valueOf(now)));
            }
            if (!rows.isEmpty()) {
                jdbc.batchUpdate("INSERT INTO state_portal_linked_companies (accounting_firm_id, company_id, read_at)"
                        + " VALUES (:firm, :company, :now)", rows.toArray(new MapSqlParameterSource[0]));
            }
            jdbc.update("UPDATE state_portal_linked_sync SET read_at = :now, status = 'OK', last_error_code = NULL,"
                    + " matched_count = :matched, unmatched_count = :unmatched WHERE accounting_firm_id = :firm",
                    firm.addValue("now", Timestamp.valueOf(now)).addValue("matched", matched.size())
                            .addValue("unmatched", unmatched));
        });
    }

    /** CA-PES-21: a failure keeps the previous list; only the status and the code are written. */
    public void saveFailure(UUID firmId, String status, String code) {
        jdbc.update("UPDATE state_portal_linked_sync SET status = :status, last_error_code = :code WHERE accounting_firm_id = :firm",
                new MapSqlParameterSource("firm", firmId.toString()).addValue("status", status).addValue("code", code));
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
