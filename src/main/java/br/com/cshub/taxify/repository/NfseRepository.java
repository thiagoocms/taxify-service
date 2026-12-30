package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.common.InListChunks;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.domain.fiscaldocument.Nfse;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The service invoices ({@code from Nfse}, FD-RN-04): an id of another type is "not found" here (FD-RN-17). */
@Repository
public interface NfseRepository extends AbstractJpaRepository<Nfse, UUID>, FiscalDocumentSourceRepository {

    String CANCELED = "br.com.cshub.taxify.enumerated.FiscalDocumentStatus.CANCELED";

    Optional<Nfse> findByCompany_IdAndAccessKey(UUID companyId, String accessKey);

    /**
     * The company's NFS-e of a window that a provider itself delivered in the period mode, any direction - compared
     * with SIEG's count before downloading the window (A1). Index idx_fd_company_type_issue.
     */
    @Query("select count(n) from Nfse n where n.company.id = :companyId and n.issueDate >= :from and n.issueDate < :to"
            + " and exists (select s.id from FiscalDocumentSource s where s.document = n and s.source = :source"
            + "             and s.retrievalMode = :mode)")
    long countDeliveredBy(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                          @Param("source") DocumentSourceKey source, @Param("mode") RetrievalMode mode);

    /**
     * The service notes screen; every filter optional (null = any). {@code role}: the company's role, from the API's
     * PRESTADA/TOMADA/TERCEIRO (LegacyNfseDirection). {@code onlySiegBefore}: seen by SIEG before it and never by the
     * ADN; {@code onlyAdnBefore}: the other way round ({@code fiscal_document_sources}).
     */
    String SEARCH_QUERY = "select n from Nfse n where n.company.id = :companyId and n.deleted = false"
            + " and n.issueDate >= :from and n.issueDate < :to"
            + " and (:role is null or n.companyRole = :role)"
            + " and (:participant is null or lower(n.issuer.name) like :participant or lower(n.recipient.name) like :participant"
            + "      or n.issuer.document like :participant or n.recipient.document like :participant)"
            + " and (:number is null or n.number = :number)"
            + " and (:onlyRetained = false or n.iss.withheld = true or n.withholdings.irrf > 0 or n.withholdings.csll > 0"
            + "      or n.withholdings.inss > 0 or (n.pisCofinsWithheld = true and (n.pisAmount > 0 or n.cofinsAmount > 0)))"
            + " and (:onlySiegBefore is null"
            + "      or (exists (select s.id from FiscalDocumentSource s where s.document = n and s.source = :sieg"
            + "                  and s.firstSeenAt < :onlySiegBefore)"
            + "      and not exists (select s.id from FiscalDocumentSource s where s.document = n and s.source = :adn)))"
            + " and (:onlyAdnBefore is null"
            + "      or (exists (select s.id from FiscalDocumentSource s where s.document = n and s.source = :adn"
            + "                  and s.firstSeenAt < :onlyAdnBefore)"
            + "      and not exists (select s.id from FiscalDocumentSource s where s.document = n and s.source = :sieg)))";

    @Query(SEARCH_QUERY)
    Page<Nfse> search(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from,
                      @Param("to") LocalDateTime to, @Param("role") CompanyDocumentRole role,
                      @Param("participant") String participant, @Param("number") String number,
                      @Param("onlyRetained") boolean onlyRetained,
                      @Param("onlySiegBefore") LocalDateTime onlySiegBefore,
                      @Param("onlyAdnBefore") LocalDateTime onlyAdnBefore,
                      @Param("sieg") DocumentSourceKey sieg, @Param("adn") DocumentSourceKey adn, Pageable pageable);

    /** The same query as {@link #search}, one page at a time without the count - the XML export reads the whole list this way. */
    @Query(SEARCH_QUERY)
    Slice<Nfse> searchSlice(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from,
                           @Param("to") LocalDateTime to, @Param("role") CompanyDocumentRole role,
                           @Param("participant") String participant, @Param("number") String number,
                           @Param("onlyRetained") boolean onlyRetained,
                           @Param("onlySiegBefore") LocalDateTime onlySiegBefore,
                           @Param("onlyAdnBefore") LocalDateTime onlyAdnBefore,
                           @Param("sieg") DocumentSourceKey sieg, @Param("adn") DocumentSourceKey adn, Pageable pageable);

    /**
     * The retentions' source (M1): the companies' non-canceled NFS-e of a competence that can give a retention or an
     * issue - ISS marked as withheld, PIS/COFINS marked as withheld ({@link Nfse#withheldPis()}) or IRRF, CSLL or INSS
     * withheld above zero (RetentionCalculator reads nothing else). In two steps (perf/retencoes-2): the keys from the
     * covering index idx_fd_nfse_retention_cover (no read of the wide rows of the notes without a retention, which in
     * production came from disk), then only the notes found, by primary key, in the order of the first step.
     */
    default List<Nfse> findForRetentions(Collection<UUID> companyIds, LocalDate from, LocalDate to) {
        return InListChunks.fetchInOrder(findIdsForRetentions(companyIds, from, to), this::findAllByIdIn, Nfse::getId);
    }

    /** First step of {@link #findForRetentions}: every column read is in idx_fd_nfse_retention_cover (V91_20). */
    @Query("select n.id from Nfse n where n.company.id in :companyIds and n.deleted = false"
            + " and n.status <> " + CANCELED + " and n.competence between :from and :to"
            + " and (n.iss.withheld = true or n.pisCofinsWithheld = true or n.withholdings.irrf > 0"
            + "      or n.withholdings.csll > 0 or n.withholdings.inss > 0)")
    List<UUID> findIdsForRetentions(@Param("companyIds") Collection<UUID> companyIds,
                                    @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** NR-RN-13: how many notes the report of the period would read (index idx_fd_company_type_issue, no row read). */
    @Query("select count(n) from Nfse n where n.company.id = :companyId and n.deleted = false"
            + " and n.issueDate >= :from and n.issueDate < :to")
    long countForReport(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** NR-RN-13: the report's notes in one projection query (the columns it prints, nothing else), any role and status. */
    @Query("select new br.com.cshub.taxify.repository.NfseReportRow(n.id, n.number, n.issueDate, n.companyRole, n.status,"
            + " n.issuer.name, n.issuer.document, n.recipient.name, n.recipient.document, n.incidenceCityCode, n.totalAmount,"
            + " n.iss.amount, n.iss.withheld, n.iss.withheldAmount, n.withholdings.irrf, n.pisAmount, n.cofinsAmount,"
            + " n.pisCofinsWithheld, n.withholdings.csll, n.withholdings.inss)"
            + " from Nfse n where n.company.id = :companyId and n.deleted = false"
            + " and n.issueDate >= :from and n.issueDate < :to")
    List<NfseReportRow> findForReport(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from,
                                      @Param("to") LocalDateTime to);

    /** The NFS-e of the keys (primary key range). */
    @Query("select n from Nfse n where n.id in :ids")
    List<Nfse> findAllByIdIn(@Param("ids") Collection<UUID> ids);

    /**
     * The period's notes that aren't canceled - totals and retentions -, with their origins in the same query (the
     * totals read where each note was seen: one query for the screen, never one per note).
     */
    @Query("select distinct n from Nfse n left join fetch n.sources where n.company.id = :companyId and n.deleted = false"
            + " and n.status <> " + CANCELED + " and n.issueDate >= :from and n.issueDate < :to")
    List<Nfse> findActiveInPeriod(@Param("companyId") UUID companyId, @Param("from") LocalDateTime from,
                                  @Param("to") LocalDateTime to);
}
