package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.RequestIds;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.dominioexport.DominioExport;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.History;
import br.com.cshub.taxify.repository.DominioExportRepository;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/** The history of the exports (DOM-RN-25, route 6.4): written in a transaction of its own, read by company, latest first. */
@Service
public class DominioExportHistoryService {

    private static final Logger log = LoggerFactory.getLogger(DominioExportHistoryService.class);
    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;

    private final DominioExportRepository repository;
    private final CompanyValidation companyValidation;
    private final MessageService messages;
    private final TransactionTemplate ownTransaction;

    public DominioExportHistoryService(DominioExportRepository repository, CompanyValidation companyValidation,
                                       MessageService messages, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.companyValidation = companyValidation;
        this.messages = messages;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * An auxiliary write (DOM-RN-25): it never stops the export - a failure is logged by its class and the export goes
     * on without an id.
     */
    public Optional<UUID> record(DominioExport.Summary summary) {
        try {
            // the try/catch wraps the transaction: a failed flush marks it rollback-only, so a catch inside it would still
            // end in an UnexpectedRollbackException at the commit
            return Optional.ofNullable(ownTransaction.execute(status ->
                    repository.saveAndFlush(new DominioExport(summary)).getId()));
        } catch (RuntimeException failure) {
            log.warn("dominio.export.history.failed error={}", failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @Transactional(readOnly = true)
    public Page<History> list(String companyId, Integer page, Integer size) {
        Company company = companyValidation.checkExist(RequestIds.parse(companyId, messages));
        int pageSize = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        PageRequest request = PageRequest.of(Math.max(0, page == null ? 0 : page), pageSize,
                Sort.by(Sort.Direction.DESC, "createdDate").and(Sort.by(Sort.Direction.DESC, "id")));
        return repository.findByCompanyId(company.getId(), request).map(export -> new History(export.getId().toString(),
                export.getCreatedDate(), export.getUserName(), export.getPeriodStart(), export.getPeriodEnd(),
                export.getExportedNotes(), export.getExportedItems(), export.getExcludedNotes(), export.getFileSha256(), export.getFormat(),
                export.getMirroredNotes(), export.getMirroredItems()));
    }
}
