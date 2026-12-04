package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.subscription.CurrentPlanServiceRow;
import br.com.cshub.taxify.domain.subscription.Subscription;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface SubscriptionRepository extends AbstractJpaRepository<Subscription, UUID> {

    // Overlap check: entity.startDate <= requestedEndDate AND entity.endDate >= requestedStartDate
    boolean existsByCompanyIdAndDeletedIsFalseAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
            UUID companyId, LocalDate requestedEndDate, LocalDate requestedStartDate);

    boolean existsByCompanyIdAndDeletedIsFalseAndIdNotAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
            UUID companyId, UUID excludeId, LocalDate requestedEndDate, LocalDate requestedStartDate);

    // "Vigente": entity.startDate <= referenceDate <= entity.endDate. Pass the same date (today) for both.
    Optional<Subscription> findFirstByCompanyIdAndDeletedIsFalseAndStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDateDesc(
            UUID companyId, LocalDate referenceDateForStart, LocalDate referenceDateForEnd);

    /**
     * Every "vigente" subscription on {@code day} - company id, start date, subscription id, plan id - in one query, for
     * the capture panel (CP-RN-05): the same filter as the method above; the most recent start is picked in memory
     * (CaptureEntitlement).
     */
    @Query("select s.company.id, s.startDate, s.id, s.plan.id from Subscription s"
            + " where s.deleted = false and s.startDate <= :day and s.endDate >= :day")
    List<Object[]> findCurrentPlans(@Param("day") LocalDate day);

    /**
     * Every "vigente" subscription on {@code day} with each service of its plan (one row per service; a plan without
     * services, or no plan, gives one row with a null service) - the same filter as
     * {@link #findFirstByCompanyIdAndDeletedIsFalseAndStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDateDesc},
     * for every company in one query. The schedulers pick each company's most recent one in memory
     * ({@code CurrentPlans}).
     */
    @Query("select new br.com.cshub.taxify.domain.subscription.CurrentPlanServiceRow(s.company.id, s.startDate, s.id, ps)"
            + " from Subscription s left join s.plan p left join p.services ps"
            + " where s.deleted = false and s.startDate <= :day and s.endDate >= :day")
    List<CurrentPlanServiceRow> findCurrentPlanServices(@Param("day") LocalDate day);

    /**
     * {@link #findCurrentPlanServices} of one firm's companies only - the map of a state portal import (spec 2026-12-04,
     * PES-RN-07): one query per request, whatever the number of companies.
     */
    @Query("select new br.com.cshub.taxify.domain.subscription.CurrentPlanServiceRow(s.company.id, s.startDate, s.id, ps)"
            + " from Subscription s left join s.plan p left join p.services ps"
            + " where s.deleted = false and s.startDate <= :day and s.endDate >= :day"
            + " and s.company.accountingFirm.id = :firmId")
    List<CurrentPlanServiceRow> findCurrentPlanServicesOfFirm(@Param("day") LocalDate day, @Param("firmId") UUID firmId);
}
