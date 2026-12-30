package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.fronteira.FronteiraAdjustment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface FronteiraAdjustmentRepository extends AbstractJpaRepository<FronteiraAdjustment, UUID> {

    /** AJ-RN-13: every active adjustment of the company's period - one indexed query per report. */
    @Query("select a from FronteiraAdjustment a where a.company.id = :companyId and a.period = :period")
    List<FronteiraAdjustment> findOfPeriod(@Param("companyId") UUID companyId, @Param("period") String period);

    /**
     * The adjustments of a note, read with a lock: a plain read of an InnoDB transaction that started before the lock of
     * the document would show the state from before the other writer committed (AJ-RN-09).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from FronteiraAdjustment a where a.company.id = :companyId and a.period = :period and a.documentId = :documentId")
    List<FronteiraAdjustment> findOfDocumentForUpdate(@Param("companyId") UUID companyId, @Param("period") String period,
                                                      @Param("documentId") UUID documentId);

    /** The note of an adjustment - read as an id only, so the adjustment itself is first loaded under the lock of the note. */
    @Query("select a.documentId from FronteiraAdjustment a where a.id = :id and a.company.id = :companyId")
    Optional<UUID> findDocumentIdOfCompany(@Param("id") UUID id, @Param("companyId") UUID companyId);

    /** Also read with a lock, after the document's (see {@link #findOfDocumentForUpdate}). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from FronteiraAdjustment a where a.id = :id and a.company.id = :companyId")
    Optional<FronteiraAdjustment> findOfCompanyForUpdate(@Param("id") UUID id, @Param("companyId") UUID companyId);
}
