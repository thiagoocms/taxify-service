package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.manualrectification.ManualRectificationEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/** The trail of the manual rectification: insert and read only. */
@Repository
public interface ManualRectificationEventRepository extends JpaRepository<ManualRectificationEvent, UUID> {

    @Query(value = "select e from ManualRectificationEvent e where e.documentId = :documentId order by e.createdAt desc, e.id",
            countQuery = "select count(e) from ManualRectificationEvent e where e.documentId = :documentId")
    Page<ManualRectificationEvent> findOfDocument(@Param("documentId") UUID documentId, Pageable page);
}
