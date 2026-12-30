package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProductFiscalRuleRepository extends AbstractJpaRepository<ProductFiscalRule, UUID> {

    List<ProductFiscalRule> findByCompany_IdAndDeletedIsFalse(UUID companyId);

    /** The rule of the code pinned to exactly this supplier (digits), not the general one - the "aplicar na regra" of the manual rectification. */
    @Query("select r from ProductFiscalRule r where r.company.id = :companyId and r.deleted = false"
            + " and r.productCode = :productCode and r.supplierDocument = :supplier")
    List<ProductFiscalRule> findOfSupplier(@Param("companyId") UUID companyId, @Param("productCode") String productCode,
                                          @Param("supplier") String supplierDocument);

    /** Another active rule for the same code and supplier (null = the general rule); {@code id} null on create. */
    @Query("select count(r) > 0 from ProductFiscalRule r where r.company.id = :companyId and r.deleted = false"
            + " and r.productCode = :productCode"
            + " and ((:supplier is null and r.supplierDocument is null) or r.supplierDocument = :supplier)"
            + " and (:id is null or r.id <> :id)")
    boolean existsDuplicate(@Param("companyId") UUID companyId, @Param("productCode") String productCode,
                            @Param("supplier") String supplierDocument, @Param("id") UUID id);

    /**
     * Companies (not deleted) with at least one active rule - the ones the scheduled rectification has work for - with
     * the CNPJ in the same query (the eager document would cost one more query per batch of companies).
     */
    @Query("select c from Company c join fetch c.document where c.deleted = false and exists"
            + " (select 1 from ProductFiscalRule r where r.company = c and r.deleted = false)")
    List<Company> findCompaniesWithRules();

    @Query("select max(r.lastModifiedDate) from ProductFiscalRule r where r.company.id = :companyId")
    Optional<LocalDateTime> findMaxLastModifiedDateByCompanyId(UUID companyId);

    @Query("select r.productCode from ProductFiscalRule r "
            + "where r.company.id = :companyId and r.deleted = false and r.productCode in :productCodes")
    List<String> findProductCodesWithRule(@Param("companyId") UUID companyId, @Param("productCodes") Collection<String> productCodes);
}
