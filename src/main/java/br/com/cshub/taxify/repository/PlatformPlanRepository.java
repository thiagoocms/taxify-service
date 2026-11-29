package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.platformplan.PlatformPlan;
import jakarta.persistence.QueryHint;
import org.hibernate.jpa.HibernateHints;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PlatformPlanRepository extends AbstractJpaRepository<PlatformPlan, UUID> {

    /** A code already used - counting the deleted plans too (uk_platform_plans_code holds for every row). */
    boolean existsByCode(String code);

    /** The catalog, in the showcase order (a few dozen rows: read whole, filtered in memory). */
    @Query("select p from PlatformPlan p where p.deleted = false order by p.displayOrder asc, p.name asc, p.id asc")
    List<PlatformPlan> findCatalog();

    /**
     * Locks the plan's row until the end of the transaction (SELECT ... FOR UPDATE): publishing, creating and editing
     * versions of the same plan never overlap, also between two instances. Empty when the plan doesn't exist.
     */
    @QueryHints(@QueryHint(name = HibernateHints.HINT_FLUSH_MODE, value = "COMMIT"))
    @Query(value = "SELECT id FROM platform_plans WHERE id = :id AND deleted = 0 FOR UPDATE", nativeQuery = true)
    List<String> lockById(@Param("id") String id);

    default boolean lock(UUID id) {
        return !lockById(id.toString()).isEmpty();
    }
}
