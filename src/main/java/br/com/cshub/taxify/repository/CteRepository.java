package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.fiscaldocument.Cte;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * CT-e only ({@code from Cte}, FD-RN-04): the CT-e screen (NSU-RN-32) and the re-read of the copied ones (NSU-RN-34).
 * The list reads {@code idx_fd_company_type_issue} (company, type, issue date); roles, status, key and search are
 * filtered after the index (a carrier reads its own rows of the period).
 */
@Repository
public interface CteRepository extends AbstractJpaRepository<Cte, UUID> {

    /**
     * The company's CT-e of the period. {@code anyRole} false = every role; otherwise at least one of the flagged roles.
     * {@code like} (lower case, with %) matches the number or a participant's name; {@code digits} (with %) a
     * participant's document. {@code restrictIds} false = no restriction by id ({@code ids} ignored). {@code bySource}
     * true = only the CT-e seen in {@code source} (CTD-RN-15: {@code exists} on {@code fiscal_document_sources}, never a
     * join - one row per CT-e).
     */
    String SEARCH_QUERY = "select c from Cte c where c.company.id = :companyId and c.deleted = false"
            + " and c.issueDate >= :from and c.issueDate < :to"
            + " and (:status is null or c.status = :status)"
            + " and (:anyRole = false"
            + "      or (:issuer = true and c.participation.issuer = true) or (:sender = true and c.participation.sender = true)"
            + "      or (:shipper = true and c.participation.shipper = true) or (:receiver = true and c.participation.receiver = true)"
            + "      or (:recipient = true and c.participation.recipient = true) or (:taker = true and c.participation.taker = true))"
            + " and (:like is null or c.number like :like or lower(c.issuer.name) like :like or lower(c.recipient.name) like :like"
            + "      or lower(c.sender.name) like :like or lower(c.shipper.name) like :like or lower(c.receiver.name) like :like"
            + "      or lower(c.taker.name) like :like"
            + "      or (:digits is not null and (c.issuer.document like :digits or c.recipient.document like :digits"
            + "          or c.sender.document like :digits or c.shipper.document like :digits or c.receiver.document like :digits"
            + "          or c.taker.document like :digits)))"
            + " and (:restrictIds = false or c.id in :ids)"
            + " and (:bySource = false or exists (select 1 from FiscalDocumentSource s where s.document.id = c.id"
            + "      and s.source = :source))";

    @Query(SEARCH_QUERY)
    Page<Cte> search(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                     @Param("status") FiscalDocumentStatus status, @Param("anyRole") boolean anyRole,
                     @Param("issuer") boolean issuer, @Param("sender") boolean sender, @Param("shipper") boolean shipper,
                     @Param("receiver") boolean receiver, @Param("recipient") boolean recipient, @Param("taker") boolean taker,
                     @Param("like") String like, @Param("digits") String digits, @Param("restrictIds") boolean restrictIds,
                     @Param("ids") Collection<UUID> ids, @Param("bySource") boolean bySource,
                     @Param("source") DocumentSourceKey source, Pageable pageable);

    /** The same query as {@link #search}, one page at a time without the count - the XML export reads the whole list this way. */
    @Query(SEARCH_QUERY)
    Slice<Cte> searchSlice(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                          @Param("status") FiscalDocumentStatus status, @Param("anyRole") boolean anyRole,
                          @Param("issuer") boolean issuer, @Param("sender") boolean sender, @Param("shipper") boolean shipper,
                          @Param("receiver") boolean receiver, @Param("recipient") boolean recipient, @Param("taker") boolean taker,
                          @Param("like") String like, @Param("digits") String digits, @Param("restrictIds") boolean restrictIds,
                          @Param("ids") Collection<UUID> ids, @Param("bySource") boolean bySource,
                          @Param("source") DocumentSourceKey source, Pageable pageable);

    @Query("select c from Cte c where c.id in :ids and c.company.id = :companyId and c.deleted = false order by c.issueDate desc, c.id")
    List<Cte> findOfCompany(@Param("companyId") UUID companyId, @Param("ids") Collection<UUID> ids);

    /** NSU-RN-34: where the XML of the CT-e is (read before the re-read's transaction). */
    @Query("select c.xmlFilePath from Cte c where c.id = :id and c.deleted = false and c.xmlPurgedAt is null")
    Optional<String> findXmlPath(@Param("id") UUID id);
}
