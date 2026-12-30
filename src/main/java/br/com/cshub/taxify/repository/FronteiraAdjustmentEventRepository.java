package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.fronteira.FronteiraAdjustmentEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** The trail of the manual ICMS adjustments: insert and read only. */
@Repository
public interface FronteiraAdjustmentEventRepository extends JpaRepository<FronteiraAdjustmentEvent, UUID> {

    @Query("select e from FronteiraAdjustmentEvent e where e.companyId = :companyId and e.period = :period"
            + " and e.documentId = :documentId order by e.createdAt desc, e.id")
    List<FronteiraAdjustmentEvent> findOfDocument(@Param("companyId") UUID companyId, @Param("period") String period,
                                                  @Param("documentId") UUID documentId, Pageable page);
}
