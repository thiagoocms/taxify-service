package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.feature.FeatureFlagEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface FeatureFlagEventRepository extends JpaRepository<FeatureFlagEvent, UUID> {

    /** The feature's history, most recent first (index feature_flag_id, created_date). */
    @Query("select e from FeatureFlagEvent e where e.flagId = :flagId order by e.createdDate desc")
    Page<FeatureFlagEvent> history(@Param("flagId") UUID flagId, Pageable pageable);
}
