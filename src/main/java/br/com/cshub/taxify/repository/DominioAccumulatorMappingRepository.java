package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.dominioexport.DominioAccumulatorMapping;
import br.com.cshub.taxify.common.AbstractJpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The Domínio accumulators (DOM-RN-28): small table, a few hundred rows at most, so the lists are not paged. */
@Repository
public interface DominioAccumulatorMappingRepository extends AbstractJpaRepository<DominioAccumulatorMapping, UUID> {

    /** The firm's own mappings (no company), by CFOP. */
    @Query("select m from DominioAccumulatorMapping m where m.accountingFirm.id = :firmId and m.company is null"
            + " and m.deleted = false order by m.entryCfop")
    List<DominioAccumulatorMapping> findOfFirm(@Param("firmId") UUID firmId);

    /** The mappings of one company and of its firm, by CFOP and scope - one query (no N+1). */
    @Query("select m from DominioAccumulatorMapping m left join fetch m.company where m.accountingFirm.id = :firmId"
            + " and (m.company is null or m.company.id = :companyId) and m.deleted = false"
            + " order by m.entryCfop, m.scopeKey")
    List<DominioAccumulatorMapping> findOfFirmAndCompany(@Param("firmId") UUID firmId, @Param("companyId") UUID companyId);

    @Query("select m from DominioAccumulatorMapping m left join fetch m.company join fetch m.accountingFirm"
            + " where m.id = :id and m.deleted = false")
    Optional<DominioAccumulatorMapping> findActive(@Param("id") UUID id);

    @Query("select count(m) > 0 from DominioAccumulatorMapping m where m.accountingFirm.id = :firmId"
            + " and m.scopeKey = :scopeKey and m.entryCfop = :cfop and m.deleted = false")
    boolean existsActive(@Param("firmId") UUID firmId, @Param("scopeKey") String scopeKey, @Param("cfop") String cfop);
}
