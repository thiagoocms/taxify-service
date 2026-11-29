package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.platformplan.FirmPlanAssignment;
import jakarta.persistence.QueryHint;
import org.hibernate.jpa.HibernateHints;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The firms' plan assignments (VP-RN-01): the current one per firm ({@code current_firm_id}, unique), the history and
 * the readings of the console in one query for a whole page. Only inserts and the closing of the current row are ever
 * written (the entity's other columns are not updatable).
 */
@Repository
public interface FirmPlanAssignmentRepository extends AbstractJpaRepository<FirmPlanAssignment, UUID> {

    /** The firm's current assignment, without a lock (the screens). */
    @Query("select a from FirmPlanAssignment a where a.accountingFirmId = :firmId and a.endedAt is null")
    Optional<FirmPlanAssignment> findCurrent(@Param("firmId") UUID firmId);

    /**
     * The firm's current assignment read with SELECT ... FOR UPDATE (the latest committed row, locked until the end of
     * the transaction), by the generated unique column. Native for the reason of {@link AccountingFirmRepository}: the id
     * goes as text.
     */
    @QueryHints(@QueryHint(name = HibernateHints.HINT_FLUSH_MODE, value = "COMMIT"))
    @Query(value = "SELECT * FROM firm_plan_assignments WHERE current_firm_id = :firmId FOR UPDATE", nativeQuery = true)
    Optional<FirmPlanAssignment> findCurrentForUpdate(@Param("firmId") String firmId);

    default Optional<FirmPlanAssignment> findCurrentForUpdate(UUID firmId) {
        return findCurrentForUpdate(firmId.toString());
    }

    /**
     * The limits of the current assignment and the plan's current name - max_companies, max_users, name - read with a
     * shared lock (VP-RN-09: decided again under the firm's lock, it sees what a change just committed). Empty without
     * a current assignment.
     */
    @QueryHints(@QueryHint(name = HibernateHints.HINT_FLUSH_MODE, value = "COMMIT"))
    @Query(value = "SELECT a.max_companies, a.max_users, p.name FROM firm_plan_assignments a"
            + " JOIN platform_plans p ON p.id = a.platform_plan_id WHERE a.current_firm_id = :firmId LOCK IN SHARE MODE",
            nativeQuery = true)
    List<Object[]> findCurrentLimitsLocking(@Param("firmId") String firmId);

    /** The same without a lock - max companies, max users, the plan's current name (the screens and the pre-check). */
    @Query("select a.maxCompanies, a.maxUsers, p.name from FirmPlanAssignment a join PlatformPlan p on p.id = a.planId"
            + " where a.accountingFirmId = :firmId and a.endedAt is null")
    List<Object[]> findCurrentLimits(@Param("firmId") UUID firmId);

    /** The history (VP-RN-16), newest first. */
    @Query(value = "select a from FirmPlanAssignment a where a.accountingFirmId = :firmId order by a.recordedAt desc, a.id",
            countQuery = "select count(a) from FirmPlanAssignment a where a.accountingFirmId = :firmId")
    Page<FirmPlanAssignment> history(@Param("firmId") UUID firmId, Pageable pageable);

    /** The current assignments of these firms - one query for the console's list (VP-RN-16, CT-VP-28). */
    @Query("select a from FirmPlanAssignment a where a.accountingFirmId in :firmIds and a.endedAt is null")
    List<FirmPlanAssignment> findCurrentOf(@Param("firmIds") Collection<UUID> firmIds);

    /** Current assignments per plan: [plan id, count] (the catalog's {@code subscriptionsCount}). */
    @Query("select a.planId, count(a) from FirmPlanAssignment a where a.planId in :planIds and a.endedAt is null"
            + " group by a.planId")
    List<Object[]> countCurrentByPlanRows(@Param("planIds") Collection<UUID> planIds);

    @Query("select count(a) from FirmPlanAssignment a where a.planId = :planId and a.endedAt is null")
    long countCurrentByPlan(@Param("planId") UUID planId);

    default Map<UUID, Long> countCurrentByPlan(Collection<UUID> planIds) {
        Map<UUID, Long> counts = new HashMap<>();
        if (planIds.isEmpty()) {
            return counts;
        }
        for (Object[] row : countCurrentByPlanRows(planIds)) {
            counts.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        return counts;
    }
}
