package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.obligation.CompanyObligation;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CompanyObligationRepository extends AbstractJpaRepository<CompanyObligation, UUID> {

    /** The markings of some companies in a competence (day 1 of the month): the board's one query for them. */
    @Query("select o from CompanyObligation o where o.companyId in :companyIds and o.competence = :competence and o.deleted = false")
    List<CompanyObligation> findOfCompanies(@Param("companyIds") Collection<UUID> companyIds, @Param("competence") LocalDate competence);

    Optional<CompanyObligation> findByCompanyIdAndObligationTypeIdAndCompetenceAndDeletedIsFalse(UUID companyId,
                                                                                               UUID obligationTypeId,
                                                                                               LocalDate competence);
}
