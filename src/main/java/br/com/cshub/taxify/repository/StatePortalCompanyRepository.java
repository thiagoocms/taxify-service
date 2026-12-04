package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.DocumentNumbers;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The reads of the state portal capture over the firm's companies (spec 2026-12-04, PES-RN-07, 13 to 15): a fixed number
 * of statements per call whatever the number of companies, always scoped by the firm.
 */
@Repository
public class StatePortalCompanyRepository {

    /**
     * A company of the firm.
     *
     * @param cnpj              only digits (null without a document)
     * @param stateRegistration the raw "IE/UF; IE/UF" of the registration
     * @param inPortfolio       in the given user's portfolio (true when no user is given)
     */
    public record CompanyRow(UUID companyId, String name, String cnpj, boolean active, String uf, String stateRegistration,
                             boolean inPortfolio) {
    }

    /** {@code state_portal_coverage} of a company and model. */
    public record CoverageRow(UUID companyId, String model, LocalDate coveredFrom, LocalDate coveredUntil,
                              LocalDateTime lastImportAt, int documents) {
    }

    /** The outgoing notes of a company and model (any origin): the last in 90 days and how many in the last 56. */
    public record OutboundRow(UUID companyId, String model, LocalDateTime lastIssueDate, int recentNotes) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    /** V91_80: (company_id, document_type, company_role, direction, deleted, issue_date). */
    private static final String OUTBOUND_INDEX = "idx_fd_outbound";
    private final FiscalDocumentReads reads;

    public StatePortalCompanyRepository(DataSource dataSource, FiscalDocumentReads reads) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
        this.reads = reads;
    }

    /** PES-RN-07: every company of the firm not deleted, with the portfolio flag of {@code portfolioUserId}, one query. */
    public List<CompanyRow> companies(UUID firmId, UUID portfolioUserId) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("firm", firmId.toString());
        String portfolio;
        if (portfolioUserId == null) {
            portfolio = "1";
        } else {
            portfolio = "EXISTS (SELECT 1 FROM users_companies uc WHERE uc.company_id = c.id AND uc.user_id = :user"
                    + " AND uc.deleted = 0)";
            params.addValue("user", portfolioUserId.toString());
        }
        return jdbc.query("SELECT c.id, c.name, c.active, c.uf, c.state_registration, d.number, " + portfolio
                + " AS in_portfolio FROM companies c LEFT JOIN documents d ON d.id = c.document_id"
                + " WHERE c.accounting_firm_id = :firm AND c.deleted = 0 ORDER BY c.name, c.id", params, (rs, i) ->
                new CompanyRow(UUID.fromString(rs.getString("id")), rs.getString("name"),
                        DocumentNumbers.onlyDigits(rs.getString("number")), !Boolean.FALSE.equals(bool(rs.getObject("active"))),
                        rs.getString("uf"), rs.getString("state_registration"),
                        Boolean.TRUE.equals(bool(rs.getObject("in_portfolio")))));
    }

    public Map<String, CoverageRow> coverage(Collection<UUID> companyIds) {
        Map<String, CoverageRow> result = new HashMap<>();
        if (companyIds.isEmpty()) {
            return result;
        }
        jdbc.query("SELECT company_id, model, covered_from, covered_until, last_import_at, documents FROM state_portal_coverage"
                + " WHERE company_id IN (:ids)", new MapSqlParameterSource("ids", ids(companyIds)), rs -> {
            CoverageRow row = new CoverageRow(UUID.fromString(rs.getString("company_id")), rs.getString("model"),
                    date(rs.getDate("covered_from")), date(rs.getDate("covered_until")), time(rs.getTimestamp("last_import_at")),
                    rs.getInt("documents"));
            result.put(key(row.companyId(), row.model()), row);
        });
        return result;
    }

    /**
     * PES-RN-15 and 28: per company and model, the last outgoing note issued since {@code since90} and how many since
     * {@code since56}, any origin - groups of 40 companies over {@code idx_fd_outbound} (V91_80).
     */
    public Map<String, OutboundRow> outbound(Collection<UUID> companyIds, LocalDateTime since90, LocalDateTime since56) {
        Map<String, OutboundRow> result = new HashMap<>();
        if (companyIds.isEmpty()) {
            return result;
        }
        // incident of 04/12: groups of at most 40 companies over idx_fd_outbound (V91_80, forced when it exists), with the
        // statement and call timeouts - never the whole firm in one IN over the companies' whole history
        String hint = reads.forceIndex(OUTBOUND_INDEX);
        reads.read(call -> {
            for (List<UUID> batch : FiscalDocumentReads.batches(companyIds)) {
                call.jdbc().query("SELECT company_id, document_type, MAX(issue_date) AS last_issue,"
                                + " SUM(CASE WHEN issue_date >= :since56 THEN 1 ELSE 0 END) AS recent FROM fiscal_documents" + hint
                                + " WHERE company_id IN (:ids) AND document_type IN ('NFE', 'NFCE') AND company_role = 'ISSUER'"
                                + " AND direction = 'OUTBOUND' AND deleted = 0 AND issue_date >= :since90"
                                + " GROUP BY company_id, document_type",
                        new MapSqlParameterSource("ids", ids(batch)).addValue("since90", since90).addValue("since56", since56),
                        rs -> {
                            String model = "NFCE".equals(rs.getString("document_type")) ? "65" : "55";
                            OutboundRow row = new OutboundRow(UUID.fromString(rs.getString("company_id")), model,
                                    time(rs.getTimestamp("last_issue")), rs.getInt("recent"));
                            result.put(key(row.companyId(), model), row);
                        });
            }
            return null;
        });
        return result;
    }

    /**
     * PES-RN-13: the coverage of a company and model grows by an atomic upsert - GREATEST/LEAST keep the result of two
     * instances the same as in sequence (CT-PES-08). In the caller's transaction (the batch's).
     */
    public void upsertCoverage(UUID companyId, String model, UUID firmId, String providerKey, LocalDate from, LocalDate until,
                               LocalDateTime at, int documents) {
        jdbc.update("INSERT INTO state_portal_coverage (company_id, model, accounting_firm_id, provider_key, covered_from,"
                        + " covered_until, last_import_at, documents) VALUES (:company, :model, :firm, :provider, :from, :until,"
                        + " :at, :documents) ON DUPLICATE KEY UPDATE"
                        + " covered_from = LEAST(COALESCE(covered_from, VALUES(covered_from)), VALUES(covered_from)),"
                        + " covered_until = GREATEST(COALESCE(covered_until, VALUES(covered_until)), VALUES(covered_until)),"
                        + " last_import_at = GREATEST(COALESCE(last_import_at, VALUES(last_import_at)), VALUES(last_import_at)),"
                        + " documents = documents + VALUES(documents)",
                new MapSqlParameterSource().addValue("company", companyId.toString()).addValue("model", model)
                        .addValue("firm", firmId.toString()).addValue("provider", providerKey)
                        .addValue("from", Date.valueOf(from)).addValue("until", Date.valueOf(until))
                        .addValue("at", Timestamp.valueOf(at)).addValue("documents", documents));
    }

    /**
     * PES-RN-19a: the keys among {@code keys} the company already has, one query over
     * {@code uk (company_id, access_key)}.
     */
    public Map<String, UUID> existingKeys(UUID companyId, Collection<String> keys) {
        Map<String, UUID> result = new HashMap<>();
        if (keys.isEmpty()) {
            return result;
        }
        jdbc.query("SELECT id, access_key FROM fiscal_documents WHERE company_id = :company AND access_key IN (:keys)",
                new MapSqlParameterSource("company", companyId.toString()).addValue("keys", List.copyOf(keys)),
                rs -> {
                    result.put(rs.getString("access_key"), UUID.fromString(rs.getString("id")));
                });
        return result;
    }

    /** PES-RN-19a: a note already here gains the origin (the same atomic upsert as FD-RN-31). */
    public void recordSeen(UUID documentId, UUID companyId, String source, String mode, LocalDateTime at) {
        jdbc.update("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at,"
                        + " last_seen_at) VALUES (:id, :document, :company, :source, :mode, :at, :at)"
                        + " ON DUPLICATE KEY UPDATE last_seen_at = GREATEST(last_seen_at, :at)",
                new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString())
                        .addValue("document", documentId.toString()).addValue("company", companyId.toString())
                        .addValue("source", source).addValue("mode", mode).addValue("at", Timestamp.valueOf(at)));
    }

    public static String key(UUID companyId, String model) {
        return companyId + "|" + model;
    }

    private static List<String> ids(Collection<UUID> companyIds) {
        return companyIds.stream().map(UUID::toString).toList();
    }

    private static LocalDate date(Date value) {
        return value == null ? null : value.toLocalDate();
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private static Boolean bool(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        return Boolean.valueOf(value.toString());
    }
}
