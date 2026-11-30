package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.fronteira.EfiscoExtract;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface EfiscoExtractRepository extends AbstractJpaRepository<EfiscoExtract, UUID> {

    Optional<EfiscoExtract> findByCompany_IdAndPeriodAndDeletedIsFalse(UUID companyId, String period);

    /** The extracts of a competence for some companies (the month closing board): one query. */
    List<EfiscoExtract> findByCompany_IdInAndPeriodAndDeletedIsFalse(Collection<UUID> companyIds, String period);

    /** The company's imported periods, latest first. */
    List<EfiscoExtract> findByCompany_IdAndDeletedIsFalseOrderByPeriodDesc(UUID companyId);
}
