package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.CurrentFirmService;
import br.com.cshub.taxify.common.FirmScopedCrudService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.RequestIds;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.dominioexport.AccumulatorScope;
import br.com.cshub.taxify.domain.dominioexport.DominioAccumulatorMapping;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Accumulator;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.AccumulatorCreate;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.AccumulatorUpdate;
import br.com.cshub.taxify.mapper.DominioAccumulatorMapper;
import br.com.cshub.taxify.repository.DominioAccumulatorMappingRepository;
import br.com.cshub.taxify.validation.CompanyValidation;
import br.com.cshub.taxify.validation.DominioAccumulatorValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The accumulator table (DOM-RN-28 to 30, route 6.5): CFOP of entry to the Domínio accumulator code, for the firm or for
 * one company (which prevails). It is the common firm-scoped CRUD: another firm's mapping is a 404, and the extra check
 * of the company (portfolio) and of who may touch the firm's own mappings (ADMIN) lives in the validation. A read-only
 * firm cannot write (the common mechanism of the routes).
 */
@Service
public class DominioAccumulatorService extends FirmScopedCrudService<DominioAccumulatorMapping, UUID, Accumulator, Void> {

    private static final Logger log = LoggerFactory.getLogger(DominioAccumulatorService.class);

    private final DominioAccumulatorMappingRepository mappings;
    private final DominioAccumulatorMapper accumulatorMapper;
    private final DominioAccumulatorValidation accumulatorValidation;
    private final CompanyValidation companyValidation;
    private final CurrentFirmService currentFirm;
    private final MessageService messages;

    public DominioAccumulatorService(DominioAccumulatorMappingRepository repository, DominioAccumulatorMapper mapper,
                                     DominioAccumulatorValidation validation, MessageService messageService,
                                     TenantAccessService tenantAccessService, CompanyValidation companyValidation,
                                     CurrentFirmService currentFirm) {
        super(repository, mapper, validation, messageService, null, tenantAccessService,
                mapping -> mapping.getAccountingFirm().getId(), root -> root.get("accountingFirm").get("id"));
        setMessageNotFound(DominioAccumulatorValidation.NOT_FOUND);
        this.mappings = repository;
        this.accumulatorMapper = mapper;
        this.accumulatorValidation = validation;
        this.companyValidation = companyValidation;
        this.currentFirm = currentFirm;
        this.messages = messageService;
    }

    /** No company: the firm's mappings. With one: its own and the firm's, the one that applies marked {@code effective}. */
    @Transactional(readOnly = true)
    public List<Accumulator> list(String companyId) {
        if (companyId == null || companyId.isBlank()) {
            return mappings.findOfFirm(currentFirm.requireId()).stream().map(mapping -> accumulatorMapper.toModel(mapping, true)).toList();
        }
        Company company = companyValidation.checkExist(RequestIds.parse(companyId, messages));
        List<DominioAccumulatorMapping> found = mappings.findOfFirmAndCompany(company.getAccountingFirm().getId(), company.getId());
        Set<String> coveredByCompany = new HashSet<>();
        found.stream().filter(mapping -> mapping.getScope() == AccumulatorScope.COMPANY)
                .forEach(mapping -> coveredByCompany.add(mapping.getEntryCfop()));
        return found.stream().map(mapping -> accumulatorMapper.toModel(mapping,
                mapping.getScope() == AccumulatorScope.COMPANY || !coveredByCompany.contains(mapping.getEntryCfop()))).toList();
    }

    @Transactional
    public Accumulator create(AccumulatorCreate request) {
        return create(new Accumulator(null, request.companyId(), null, request.entryCfop(), request.accumulatorCode(), true));
    }

    @Override
    @Transactional
    public Accumulator create(Accumulator model) {
        try {
            Accumulator created = super.create(model);
            mappings.flush();
            changed(created, "CREATED");
            return created;
        } catch (DataIntegrityViolationException raced) {
            // two writes at once: the unique key lets one through (DOM-RN-29)
            throw accumulatorValidation.duplicate();
        }
    }

    @Transactional
    public Accumulator update(String id, AccumulatorUpdate request) {
        return update(RequestIds.parse(id, messages), new Accumulator(null, null, null, null, request.accumulatorCode(), true));
    }

    @Override
    @Transactional
    public Accumulator update(UUID id, Accumulator model) {
        Accumulator updated = super.update(id, model);
        changed(updated, "UPDATED");
        return updated;
    }

    @Transactional
    public void delete(String id) {
        delete(RequestIds.parse(id, messages));
    }

    /** The logical delete frees the CFOP of the scope for a new mapping: the id goes into the marker of the unique key. */
    @Override
    @Transactional
    public void delete(UUID id) {
        DominioAccumulatorMapping mapping = findCheckById(id);
        accumulatorValidation.checkMayChange(mapping);
        mapping.remove();
        mappings.save(mapping);
        changed(toModel(mapping), "DELETED");
    }

    @Override
    protected void checkAccess(DominioAccumulatorMapping mapping) {
        accumulatorValidation.checkVisible(mapping);
    }

    private void changed(Accumulator mapping, String action) {
        log.info("dominio.accumulator.changed firmId={} companyId={} mappingId={} action={}", currentFirm.requireId(),
                mapping.companyId() == null ? "FIRM" : mapping.companyId(), mapping.id(), action);
    }
}
