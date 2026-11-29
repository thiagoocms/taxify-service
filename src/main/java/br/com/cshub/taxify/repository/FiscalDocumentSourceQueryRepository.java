package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The origins of a page of documents (CTD-RN-15): one query for the whole page ({@code document_id IN (:ids)}, the
 * prefix of {@code uk_fiscal_document_sources}), never one per row. Read only; nothing here feeds a total (NSU-RN-30 b).
 */
@Repository
public class FiscalDocumentSourceQueryRepository {

    /** One origin: {@code SIEG}, {@code SEFAZ_DFE}, {@code UPLOAD}...; the mode; when it was first seen (Recife). */
    public record Origin(String source, String mode, LocalDateTime firstSeenAt) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public FiscalDocumentSourceQueryRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** Each document's origins, the first seen first; a document without any is absent from the map. */
    public Map<UUID, List<Origin>> originsOf(Collection<UUID> documentIds) {
        Map<UUID, List<Origin>> origins = new HashMap<>();
        if (documentIds.isEmpty()) {
            return origins;
        }
        jdbc.query("SELECT document_id, source, retrieval_mode, first_seen_at FROM fiscal_document_sources"
                        + " WHERE document_id IN (:ids) ORDER BY document_id, first_seen_at, source, retrieval_mode",
                new MapSqlParameterSource("ids", documentIds.stream().map(UUID::toString).toList()), (ResultSet rs) -> {
                    origins.computeIfAbsent(UUID.fromString(rs.getString("document_id")), id -> new ArrayList<>())
                            .add(new Origin(rs.getString("source"), rs.getString("retrieval_mode"),
                                    rs.getObject("first_seen_at", LocalDateTime.class)));
                });
        return origins;
    }
}
