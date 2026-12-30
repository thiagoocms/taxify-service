package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocument;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.Collection;

/**
 * Every fiscal document, any type ({@code from FiscalDocument}, FD-RN-04). The "XML documents" queries are the ones of the
 * notes screen, the export and the purge: NF-e, NFC-e and CT-e ({@code type(d) in (Nfe, Nfce, Cte)}) - what the old
 * old notes table held (FD-RN-15); the NFS-e have their own screen ({@link NfseRepository}).
 */
@Repository
public interface FiscalDocumentRepository extends AbstractJpaRepository<FiscalDocument, UUID>, FiscalDocumentSourceRepository {

    /**
     * The purge's mark (FD-RN-16), in a transaction of its own, before the document's files are deleted: a failure
     * later never undoes it with the files already gone. 1 = marked now, 0 = already marked (another run).
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "UPDATE fiscal_documents SET xml_purged_at = :at, last_modified_by = 'system', last_modified_date = :at"
            + " WHERE id = :id AND xml_purged_at IS NULL", nativeQuery = true)
    int markXmlPurged(@Param("id") String id, @Param("at") LocalDateTime at);

    /** Undoes {@link #markXmlPurged} when the files could not be deleted (the next run tries again). */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "UPDATE fiscal_documents SET xml_purged_at = NULL WHERE id = :id AND xml_purged_at = :at", nativeQuery = true)
    int unmarkXmlPurged(@Param("id") String id, @Param("at") LocalDateTime at);

    /** The idempotency of the import (FD-RN-12): one document per company and access key, any type. */
    boolean existsByCompany_IdAndAccessKey(UUID companyId, String accessKey);

    Optional<FiscalDocument> findFirstByCompany_IdAndAccessKey(UUID companyId, String accessKey);

    /**
     * NSU-RN-06/23: which of these companies already hold a document with one of these keys - {@code [companyId,
     * accessKey]} pairs, one query per batch (uses {@code uk_fiscal_documents_company_key}).
     */
    @Query("select d.company.id, d.accessKey from FiscalDocument d where d.company.id in :companyIds"
            + " and d.accessKey in :keys and d.deleted = false")
    List<Object[]> findHolders(@Param("companyIds") Collection<UUID> companyIds,
                               @Param("keys") Collection<String> keys);

    /**
     * MR-RN-30: the row of the note locked (`SELECT ... FOR UPDATE`, native: the MySQL 5.7 has no `FOR UPDATE OF`) until the end of
     * the transaction - every manual write and every assembly of a rectified version of that note, on any instance, goes one
     * after the other. Read it before anything else of the note: a plain read after the lock sees what the last writer committed.
     */
    @Query(value = "select d.id from fiscal_documents d where d.id = :id for update", nativeQuery = true)
    List<String> lockById(@Param("id") String id);

    /** The same lock, only on a note of this accounting firm (a user of another firm never holds the row of a note that is not theirs). */
    @Query(value = "select d.id from fiscal_documents d join companies c on c.id = d.company_id"
            + " where d.id = :id and c.accounting_firm_id = :firmId for update", nativeQuery = true)
    List<String> lockOfFirm(@Param("id") String id, @Param("firmId") String firmId);

    /** An NF-e, NFC-e or CT-e by id, not deleted - an NFS-e id is "not found" here (FD-RN-17). */
    @Query("select d from FiscalDocument d where d.id = :id and d.deleted = false and type(d) in (Nfe, Nfce, Cte)")
    Optional<FiscalDocument> findXmlDocument(@Param("id") UUID id);

    /** The NF-e, NFC-e and CT-e of these ids, not deleted. */
    @Query("select d from FiscalDocument d where d.id in :ids and d.deleted = false and type(d) in (Nfe, Nfce, Cte)")
    List<FiscalDocument> findXmlDocuments(@Param("ids") java.util.Collection<UUID> ids);

    /** The company's NF-e, NFC-e and CT-e issued in [from, to), latest first - the export and the rectification job. */
    @Query("select d from FiscalDocument d where d.company.id = :companyId and type(d) in (Nfe, Nfce, Cte)"
            + " and d.issueDate >= :from and d.issueDate < :to order by d.issueDate desc")
    List<FiscalDocument> findXmlDocumentsIssuedBetween(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from,
                                                       @Param("to") LocalDateTime to);

    String SEARCH_QUERY = "select d from FiscalDocument d where type(d) in (Nfe, Nfce, Cte) and" + FiscalDocumentSearchFilter.WHERE;

    /**
     * The notes screen: NF-e, NFC-e and CT-e matching {@link FiscalDocumentSearchFilter#WHERE} - the same predicate as
     * the cards (CF-RN-10). A CT-e has no items, so it never matches a CFOP filter (CF-RN-08).
     */
    @Query(SEARCH_QUERY)
    Page<FiscalDocument> search(@Param(FiscalDocumentSearchFilter.PARAM) FiscalDocumentSearchFilter filter, Pageable pageable);

    /** The same query as {@link #search}, one page at a time without the count - the XML export reads the whole list this way. */
    @Query(SEARCH_QUERY)
    Slice<FiscalDocument> searchSlice(@Param(FiscalDocumentSearchFilter.PARAM) FiscalDocumentSearchFilter filter, Pageable pageable);

    /**
     * NF-e, NFC-e and CT-e with a file still outside S3 (original or rectified), in id order after {@code afterId} (ids are
     * text, so the keyset compares text) - the batches FiscalXmlStorageMigration copies to the bucket.
     */
    @Query("select d from FiscalDocument d where type(d) in (Nfe, Nfce, Cte) and cast(d.id as String) > :afterId"
            + " and ((d.xmlFilePath is not null and d.xmlFilePath not like 's3://%')"
            + "      or (treat(d as GoodsInvoice).rectifiedFilePath is not null"
            + "          and treat(d as GoodsInvoice).rectifiedFilePath not like 's3://%'))"
            + " order by cast(d.id as String)")
    List<FiscalDocument> findWithFileOutsideS3(@Param("afterId") String afterId, Pageable pageable);

    /**
     * FD-RN-16: NF-e, NFC-e and CT-e whose XML file was not purged yet, issued before {@code cutoff}, in id order after
     * {@code afterId} (keyset, a page at a time) - index idx_fd_purge (xml_purged_at, issue_date). NFS-e stay out (P-FD-05).
     */
    @Query("select d from FiscalDocument d where type(d) in (Nfe, Nfce, Cte) and d.deleted = false"
            + " and d.xmlPurgedAt is null and d.issueDate < :cutoff and cast(d.id as String) > :afterId"
            + " order by cast(d.id as String)")
    List<FiscalDocument> findPurgeCandidates(@Param("cutoff") LocalDateTime cutoff, @Param("afterId") String afterId,
                                             Pageable pageable);

    /** The company's side: it issued the document ({@code company_role = ISSUER}) or not. */
    String SIDE = " and ((:issued = true and d.companyRole = br.com.cshub.taxify.enumerated.CompanyDocumentRole.ISSUER)"
            + " or (:issued = false and d.companyRole <> br.com.cshub.taxify.enumerated.CompanyDocumentRole.ISSUER))";
    String DELIVERED_BY = " and exists (select s.id from FiscalDocumentSource s where s.document = d and s.source = :source"
            + " and s.retrievalMode = :mode)";

    /**
     * What a provider itself delivered of the CT-e of a side in a window [from, to), in the period mode - the skip and the
     * "importado" of the stage SIEG_CTE (same meaning as the NF-e's, B1). Index idx on company and type, then the date.
     */
    @Query("select count(d) from Cte d where d.company.id = :companyId and d.issueDate >= :from and d.issueDate < :to" + SIDE
            + DELIVERED_BY)
    long countCteDeliveredBy(@Param("companyId") UUID companyId, @Param("issued") boolean issued,
                             @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                             @Param("source") DocumentSourceKey source, @Param("mode") RetrievalMode mode);

    /** The same for the NFC-e (stage SIEG_NFCE). */
    @Query("select count(d) from Nfce d where d.company.id = :companyId and d.issueDate >= :from and d.issueDate < :to" + SIDE
            + DELIVERED_BY)
    long countNfceDeliveredBy(@Param("companyId") UUID companyId, @Param("issued") boolean issued,
                              @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                              @Param("source") DocumentSourceKey source, @Param("mode") RetrievalMode mode);

    /** Whether a side has a CT-e issued in the window - the daily sweep of their events asks the provider only then (A2). */
    @Query("select count(d) > 0 from Cte d where d.company.id = :companyId and d.issueDate >= :from and d.issueDate < :to" + SIDE)
    boolean existsCteIssuedBetween(@Param("companyId") UUID companyId, @Param("issued") boolean issued,
                                   @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** The same for the NFC-e. */
    @Query("select count(d) > 0 from Nfce d where d.company.id = :companyId and d.issueDate >= :from and d.issueDate < :to" + SIDE)
    boolean existsNfceIssuedBetween(@Param("companyId") UUID companyId, @Param("issued") boolean issued,
                                    @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);
}
