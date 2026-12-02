package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.certificate.CertificateImportBatch;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface CertificateImportBatchRepository extends AbstractJpaRepository<CertificateImportBatch, UUID> {

    /** The batch of this firm opened by this user (CI-RN-18): any other answers empty (404). Fresh counters. */
    @Query("select b from CertificateImportBatch b join fetch b.user where b.id = :id and b.accountingFirm.id = :firmId"
            + " and b.user.id = :userId")
    Optional<CertificateImportBatch> findOwned(@Param("id") UUID id, @Param("firmId") UUID firmId, @Param("userId") UUID userId);

    /** The firm's history, newest first (6.4). The user comes in the same query. */
    @EntityGraph(attributePaths = "user")
    Page<CertificateImportBatch> findByAccountingFirm_IdOrderByStartedAtDesc(UUID firmId, Pageable pageable);
}
