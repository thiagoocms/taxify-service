package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.enumerated.PlanVersionStatus;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Versions of the Taxify plans. No update query here on purpose: a version changes only through the entity, and the
 * entity refuses any change outside DRAFT (CC-RN-01, immutability).
 */
@Repository
public interface PlatformPlanVersionRepository extends AbstractJpaRepository<PlatformPlanVersion, UUID> {

    /** The versions of these plans in these states (the published ones of the showcase, plus the drafts of the console). */
    @Query("select v from PlatformPlanVersion v where v.planId in :planIds and v.status in :statuses")
    List<PlatformPlanVersion> findByPlansAndStatuses(@Param("planIds") Collection<UUID> planIds,
                                                     @Param("statuses") Collection<PlanVersionStatus> statuses);

    List<PlatformPlanVersion> findByPlanIdOrderByNumberDesc(UUID planId);

    Optional<PlatformPlanVersion> findFirstByPlanIdAndStatus(UUID planId, PlanVersionStatus status);

    @Query("select coalesce(max(v.number), 0) from PlatformPlanVersion v where v.planId = :planId")
    int maxNumber(@Param("planId") UUID planId);
}
