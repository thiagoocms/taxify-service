package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.certificate.CertificateSummary;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CompanyCertificateRepository extends AbstractJpaRepository<CompanyCertificate, UUID> {

    Optional<CompanyCertificate> findByCompany_Id(UUID companyId);

    /** Every certificate of a firm, company fetched - to find one of the same CNPJ root for a branch. */
    @Query("select c from CompanyCertificate c join fetch c.company co where co.accountingFirm.id = :firmId and c.deleted = false")
    List<CompanyCertificate> findAllOfFirm(@Param("firmId") UUID firmId);

    /** Every certificate, company and CNPJ in the same query (the SEFAZ and ADN schedulers, every tick). */
    @Query("select c from CompanyCertificate c join fetch c.company co join fetch co.document where c.deleted = false")
    List<CompanyCertificate> findAllWithCompany();

    /** The firm's stored certificates without the secrets, in one query - the bulk import's check (CI-RN-07). */
    @Query("select new br.com.cshub.taxify.domain.certificate.CertificateSummary(co.id, c.cnpj, c.fingerprintSha256, c.validFrom,"
            + " c.validUntil) from CompanyCertificate c join c.company co where co.accountingFirm.id = :firmId and c.deleted = false")
    List<CertificateSummary> summariesOfFirm(@Param("firmId") UUID firmId);

    /** SHA-256 of the certificates this batch stored - the duplicates of the batch (CI-RN-07, row 7). */
    @Query("select c.fingerprintSha256 from CompanyCertificate c where c.importBatchId = :batchId and c.fingerprintSha256 is not null")
    List<String> fingerprintsOfBatch(@Param("batchId") UUID batchId);
}
