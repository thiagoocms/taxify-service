package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.manualrectification.ManualRectification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/** The header (version and fingerprint) of the manual rectification of a note: read by the id of the note. */
@Repository
public interface ManualRectificationRepository extends JpaRepository<ManualRectification, UUID> {
}
