package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code fiscal_document_references} (NSU-RN-31): the NF-e a CT-e carries. Every link is inside one company
 * ({@code company_id} on both sides) and conditional on {@code referenced_document_id IS NULL}, so two instances and
 * the daily routine link each reference once. Plain SQL in the caller's transaction.
 */
@Repository
public class FiscalDocumentReferenceRepository {

    public static final String CTE_CARRIED_NFE = "CTE_CARRIED_NFE";

    /** One carried NF-e with what the CT-e detail shows of the linked note (null when not linked). */
    public record Reference(UUID documentId, String referencedAccessKey, UUID referencedDocumentId, String nfeNumber,
                            String nfeIssuerName, String nfeDocumentType) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public FiscalDocumentReferenceRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The reference of the CT-e to a key (idempotent by uk_fdr_document_key), linked to the company's note when it is there. */
    public void record(UUID companyId, UUID cteId, String key, String actor, LocalDateTime now) {
        // ON DUPLICATE KEY (not INSERT IGNORE): a repeated reference is a no-op, but any other failure is not swallowed
        jdbc.update("INSERT INTO fiscal_document_references (id, company_id, document_id, referenced_access_key,"
                        + " referenced_document_id, reference_kind, deleted, created_by, created_date)"
                        + " SELECT :id, :company, :cte, :key, (SELECT d.id FROM fiscal_documents d WHERE d.company_id = :company"
                        + "   AND d.access_key = :key AND d.document_type IN ('NFE', 'NFCE') AND d.deleted = 0 LIMIT 1),"
                        + " :kind, 0, :actor, :now FROM DUAL ON DUPLICATE KEY UPDATE reference_kind = reference_kind",
                new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString()).addValue("company", companyId.toString())
                        .addValue("cte", cteId.toString()).addValue("key", key).addValue("kind", CTE_CARRIED_NFE)
                        .addValue("actor", actor).addValue("now", Timestamp.valueOf(now)));
    }

    /** A note just stored takes the references of the same company's CT-e that wait for its key. */
    public int linkNote(UUID companyId, String key, UUID noteId, LocalDateTime now) {
        return jdbc.update("UPDATE fiscal_document_references SET referenced_document_id = :note, last_modified_by = 'system',"
                        + " last_modified_date = :now WHERE company_id = :company AND referenced_access_key = :key"
                        + " AND referenced_document_id IS NULL",
                new MapSqlParameterSource().addValue("note", noteId.toString()).addValue("company", companyId.toString())
                        .addValue("key", key).addValue("now", Timestamp.valueOf(now)));
    }

    /** The daily routine: every reference still unlinked whose note is now in the same company. */
    public int linkPending(LocalDateTime now) {
        return jdbc.update("UPDATE fiscal_document_references r JOIN fiscal_documents d ON d.company_id = r.company_id"
                        + " AND d.access_key = r.referenced_access_key AND d.document_type IN ('NFE', 'NFCE') AND d.deleted = 0"
                        + " SET r.referenced_document_id = d.id, r.last_modified_by = 'system', r.last_modified_date = :now"
                        + " WHERE r.referenced_document_id IS NULL",
                new MapSqlParameterSource().addValue("now", Timestamp.valueOf(now)));
    }

    public long countPending() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_references WHERE referenced_document_id IS NULL",
                new MapSqlParameterSource(), Long.class);
        return count == null ? 0 : count;
    }

    /** The references of the CT-e, with the linked note's number, issuer and type. */
    public List<Reference> ofDocument(UUID cteId) {
        return jdbc.query("SELECT r.document_id, r.referenced_access_key, r.referenced_document_id, d.number, d.issuer_name,"
                        + " d.document_type FROM fiscal_document_references r LEFT JOIN fiscal_documents d"
                        + " ON d.id = r.referenced_document_id AND d.deleted = 0"
                        + " WHERE r.document_id = :cte AND r.deleted = 0 ORDER BY r.referenced_access_key",
                new MapSqlParameterSource().addValue("cte", cteId.toString()),
                (rs, i) -> new Reference(UUID.fromString(rs.getString("document_id")), rs.getString("referenced_access_key"),
                        rs.getString("referenced_document_id") == null ? null : UUID.fromString(rs.getString("referenced_document_id")),
                        rs.getString("number"), rs.getString("issuer_name"), rs.getString("document_type")));
    }

    /** {@code [references, linked]} of each CT-e - the list's {@code nfeRefCount}/{@code linkedNfeCount}, one query. */
    public Map<UUID, long[]> counts(Collection<UUID> cteIds) {
        Map<UUID, long[]> counts = new HashMap<>();
        if (cteIds.isEmpty()) {
            return counts;
        }
        jdbc.query("SELECT document_id, COUNT(*) AS refs, COUNT(referenced_document_id) AS linked"
                        + " FROM fiscal_document_references WHERE document_id IN (:ids) AND deleted = 0 GROUP BY document_id",
                new MapSqlParameterSource().addValue("ids", cteIds.stream().map(UUID::toString).toList()),
                rs -> {
                    counts.put(UUID.fromString(rs.getString("document_id")), new long[]{rs.getLong("refs"), rs.getLong("linked")});
                });
        return counts;
    }

    /** The CT-e of the company that carry the key (the note's "CT-e desta nota"). */
    public List<UUID> ctesCarrying(UUID companyId, String key) {
        return jdbc.query("SELECT DISTINCT document_id FROM fiscal_document_references WHERE company_id = :company"
                        + " AND referenced_access_key = :key AND deleted = 0",
                new MapSqlParameterSource().addValue("company", companyId.toString()).addValue("key", key),
                (rs, i) -> UUID.fromString(rs.getString(1)));
    }
}
