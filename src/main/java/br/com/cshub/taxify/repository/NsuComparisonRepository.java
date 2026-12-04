package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The parallel of the NSU with the period mode (NSU-RN-14): per company, type and side of a month, the documents only
 * the period mode delivered (for more than 24 h), only the NSU delivered, and all the NSU delivered. Counts of
 * documents by origin - never a sum of values - with {@code exists} on the origins (NSU-RN-30 b). One query per
 * screen, on {@code idx_fd_company_type_issue}.
 */
@Repository
public class NsuComparisonRepository {

    public record Row(UUID companyId, String documentType, String side, long onlyPeriod, long onlyNsu, long nsuDelivered) {
    }

    public record Key(UUID documentId, String accessKey, String number, LocalDateTime issueDate, LocalDateTime firstSeenAt) {
    }

    private static final String PERIOD = "EXISTS (SELECT 1 FROM fiscal_document_sources p WHERE p.document_id = d.id"
            + " AND p.source = 'SIEG' AND p.retrieval_mode = 'PERIOD')";
    private static final String PERIOD_OLD = "EXISTS (SELECT 1 FROM fiscal_document_sources p WHERE p.document_id = d.id"
            + " AND p.source = 'SIEG' AND p.retrieval_mode = 'PERIOD' AND p.first_seen_at < :cut)";
    private static final String NSU = "EXISTS (SELECT 1 FROM fiscal_document_sources n WHERE n.document_id = d.id"
            + " AND n.source = 'SIEG' AND n.retrieval_mode = 'NSU')";
    private static final String SIDE = "CASE WHEN d.company_role = 'ISSUER' THEN 'ISSUED' ELSE 'RECEIVED' END";
    private static final String WHERE = " FROM fiscal_documents d WHERE d.company_id IN (:companyIds)"
            + " AND d.document_type IN (:types) AND d.deleted = 0 AND d.issue_date >= :from AND d.issue_date < :to";

    private final NamedParameterJdbcTemplate jdbc;

    public NsuComparisonRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public List<Row> compare(Collection<UUID> companyIds, Collection<String> types, LocalDateTime from, LocalDateTime to,
                             LocalDateTime cut) {
        if (companyIds.isEmpty()) {
            return List.of();
        }
        // groups of at most 40 companies (incident of 04/12, FiscalDocumentReads): the rows are per company
        List<Row> result = new ArrayList<>();
        for (List<UUID> batch : FiscalDocumentReads.batches(companyIds)) {
            result.addAll(jdbc.query("SELECT d.company_id, d.document_type, " + SIDE + " AS side,"
                            + " SUM(CASE WHEN " + PERIOD_OLD + " AND NOT " + NSU + " THEN 1 ELSE 0 END) AS only_period,"
                            + " SUM(CASE WHEN " + NSU + " AND NOT " + PERIOD + " THEN 1 ELSE 0 END) AS only_nsu,"
                            + " SUM(CASE WHEN " + NSU + " THEN 1 ELSE 0 END) AS nsu_delivered"
                            + WHERE + " GROUP BY d.company_id, d.document_type, " + SIDE,
                    params(batch, types, from, to).addValue("cut", Timestamp.valueOf(cut)),
                    (rs, i) -> new Row(UUID.fromString(rs.getString("company_id")), rs.getString("document_type"), rs.getString("side"),
                            rs.getLong("only_period"), rs.getLong("only_nsu"), rs.getLong("nsu_delivered"))));
        }
        return result;
    }

    /** The keys only the period mode ({@code onlyPeriod}) or only the NSU delivered, by issue date, a page. */
    public List<Key> keys(UUID companyId, Collection<String> types, String side, boolean onlyPeriod, LocalDateTime from,
                          LocalDateTime to, LocalDateTime cut, int limit, long offset) {
        return jdbc.query("SELECT d.id, d.access_key, d.number, d.issue_date, (SELECT MIN(s.first_seen_at)"
                        + " FROM fiscal_document_sources s WHERE s.document_id = d.id AND s.source = 'SIEG') AS first_seen_at"
                        + WHERE + " AND " + SIDE + " = :side AND " + filter(onlyPeriod)
                        + " ORDER BY d.issue_date ASC, d.id ASC LIMIT :limit OFFSET :offset",
                params(List.of(companyId), types, from, to).addValue("side", side).addValue("cut", Timestamp.valueOf(cut))
                        .addValue("limit", limit).addValue("offset", offset),
                (rs, i) -> new Key(UUID.fromString(rs.getString("id")), rs.getString("access_key"), rs.getString("number"),
                        rs.getTimestamp("issue_date") == null ? null : rs.getTimestamp("issue_date").toLocalDateTime(),
                        rs.getTimestamp("first_seen_at") == null ? null : rs.getTimestamp("first_seen_at").toLocalDateTime()));
    }

    public long countKeys(UUID companyId, Collection<String> types, String side, boolean onlyPeriod, LocalDateTime from,
                          LocalDateTime to, LocalDateTime cut) {
        Long count = jdbc.queryForObject("SELECT COUNT(*)" + WHERE + " AND " + SIDE + " = :side AND " + filter(onlyPeriod),
                params(List.of(companyId), types, from, to).addValue("side", side).addValue("cut", Timestamp.valueOf(cut)), Long.class);
        return count == null ? 0 : count;
    }

    private static String filter(boolean onlyPeriod) {
        return onlyPeriod ? PERIOD_OLD + " AND NOT " + NSU : NSU + " AND NOT " + PERIOD;
    }

    private static MapSqlParameterSource params(Collection<UUID> companyIds, Collection<String> types, LocalDateTime from,
                                                LocalDateTime to) {
        return new MapSqlParameterSource().addValue("companyIds", companyIds.stream().map(UUID::toString).toList())
                .addValue("types", types).addValue("from", Timestamp.valueOf(from)).addValue("to", Timestamp.valueOf(to));
    }
}
