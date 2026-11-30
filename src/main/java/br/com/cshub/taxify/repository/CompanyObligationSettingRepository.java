package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.obligation.CompanyObligationSetting;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CompanyObligationSettingRepository extends AbstractJpaRepository<CompanyObligationSetting, UUID> {

    /** Every setting of some companies (the few exceptions of a firm): the board reads them in one query and picks by competence. */
    @Query("select s from CompanyObligationSetting s where s.companyId in :companyIds and s.deleted = false")
    List<CompanyObligationSetting> findOfCompanies(@Param("companyIds") Collection<UUID> companyIds);

    List<CompanyObligationSetting> findByCompanyIdAndDeletedIsFalseOrderByObligationCodeAscFromCompetenceAsc(UUID companyId);

    Optional<CompanyObligationSetting> findByCompanyIdAndObligationCodeAndFromCompetenceAndDeletedIsFalse(UUID companyId,
                                                                                                         String obligationCode,
                                                                                                         LocalDate fromCompetence);
}
