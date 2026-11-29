package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.feature.FeatureFlag;
import jakarta.persistence.QueryHint;
import org.hibernate.jpa.HibernateHints;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The feature catalog (ROM-RN-01): small (hundreds of rows at most), read whole by the snapshot and the console. */
@Repository
public interface FeatureFlagRepository extends JpaRepository<FeatureFlag, UUID> {

    /** The whole catalog in one query (the in-memory snapshot and the console's list). */
    @Query("select f from FeatureFlag f order by f.application asc, f.key asc")
    List<FeatureFlag> findCatalog();

    Optional<FeatureFlag> findByKey(String key);

    /**
     * Locks the feature's row until the transaction ends (two consoles, on one instance or two, change it one after the
     * other - ROM-RN-08). Native, with the flush at commit, so nothing pending is written before the lock.
     */
    @QueryHints(@QueryHint(name = HibernateHints.HINT_FLUSH_MODE, value = "COMMIT"))
    @Query(value = "SELECT id FROM feature_flags WHERE flag_key = :key FOR UPDATE", nativeQuery = true)
    List<String> lockByKey(@Param("key") String key);

    default boolean lock(String key) {
        return !lockByKey(key).isEmpty();
    }
}
