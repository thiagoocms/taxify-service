package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.platformplan.PlatformPlanEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

@Repository
public interface PlatformPlanEventRepository extends JpaRepository<PlatformPlanEvent, UUID> {

    /** The plan's history, most recent first (ties in the same microsecond: the insertion order is not kept by UUIDs). */
    @Query("select e from PlatformPlanEvent e where e.planId = :planId order by e.createdDate desc")
    Page<PlatformPlanEvent> history(@Param("planId") UUID planId, Pageable pageable);
}
