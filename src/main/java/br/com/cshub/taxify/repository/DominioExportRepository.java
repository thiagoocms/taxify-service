package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.dominioexport.DominioExport;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/** The history of the exports to the Domínio (DOM-RN-25), by company, latest first - index (company_id, created_date). */
@Repository
public interface DominioExportRepository extends JpaRepository<DominioExport, UUID> {

    Page<DominioExport> findByCompanyId(UUID companyId, Pageable pageable);
}
