package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.manualrectification.ManualRectificationField;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** The active manual corrections: by note (the screen and the assembly), by page of notes and by company (the conference). */
@Repository
public interface ManualRectificationFieldRepository extends JpaRepository<ManualRectificationField, UUID> {

    @Query("select f from ManualRectificationField f where f.documentId = :documentId order by f.itemNumber, f.field")
    List<ManualRectificationField> findOfDocument(@Param("documentId") UUID documentId);

    @Query("select f from ManualRectificationField f where f.documentId in :documentIds")
    List<ManualRectificationField> findOfDocuments(@Param("documentIds") Collection<UUID> documentIds);

    @Query("select f from ManualRectificationField f where f.companyId = :companyId")
    List<ManualRectificationField> findOfCompany(@Param("companyId") UUID companyId);
}
