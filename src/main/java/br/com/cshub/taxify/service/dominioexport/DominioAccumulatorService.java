package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.CurrentFirmService;
import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.RequestIds;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.dominioexport.AccumulatorScope;
import br.com.cshub.taxify.domain.dominioexport.DominioAccumulatorMapping;
import br.com.cshub.taxify.domain.dominioexport.EntryCfopResolver;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Accumulator;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.AccumulatorCreate;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.AccumulatorUpdate;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.DominioAccumulatorMappingRepository;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The accumulator table (DOM-RN-28 to 30, route 6.5): CFOP of entry to the Domínio accumulator code, for the firm or for
 * one company (which prevails). Who edits: the firm's mappings are the ADMIN's; a company's, the ADMIN or whoever has
 * {@code FISCAL_RULES_MANAGE} (declared on the route) with the company in the portfolio. A mapping of another firm - or
 * of a company outside the portfolio - is a 404. A read-only firm cannot write (the common mechanism of the routes).
 */
@Service
public class DominioAccumulatorService {

    private static final Logger log = LoggerFactory.getLogger(DominioAccumulatorService.class);
    private static final Pattern CODE = Pattern.compile("\\d{1,10}");
    private static final String NOT_FOUND = "error.dominioExport.accumulator.not.found";

    private final DominioAccumulatorMappingRepository repository;
    private final CompanyValidation companyValidation;
    private final CurrentFirmService currentFirm;
    private final CurrentUserService currentUser;
    private final TenantAccessService tenantAccess;
    private final MessageService messages;

    public DominioAccumulatorService(DominioAccumulatorMappingRepository repository, CompanyValidation companyValidation,
                                     CurrentFirmService currentFirm, CurrentUserService currentUser,
                                     TenantAccessService tenantAccess, MessageService messages) {
        this.repository = repository;
        this.companyValidation = companyValidation;
        this.currentFirm = currentFirm;
        this.currentUser = currentUser;
        this.tenantAccess = tenantAccess;
        this.messages = messages;
    }

    /** No company: the firm's mappings. With one: its own and the firm's, the one that applies marked {@code effective}. */
    @Transactional(readOnly = true)
    public List<Accumulator> list(String companyId) {
        if (companyId == null || companyId.isBlank()) {
            return repository.findOfFirm(currentFirm.requireId()).stream().map(mapping -> toDto(mapping, true)).toList();
        }
        Company company = companyValidation.checkExist(RequestIds.parse(companyId, messages));
        List<DominioAccumulatorMapping> found = repository.findOfFirmAndCompany(company.getAccountingFirm().getId(), company.getId());
        Set<String> coveredByCompany = new HashSet<>();
        found.stream().filter(mapping -> mapping.getScope() == AccumulatorScope.COMPANY)
                .forEach(mapping -> coveredByCompany.add(mapping.getEntryCfop()));
        return found.stream().map(mapping -> toDto(mapping,
                mapping.getScope() == AccumulatorScope.COMPANY || !coveredByCompany.contains(mapping.getEntryCfop()))).toList();
    }

    @Transactional
    public Accumulator create(AccumulatorCreate request) {
        String cfop = checkCfop(request.entryCfop());
        String code = checkCode(request.accumulatorCode());
        Company company = request.companyId() == null || request.companyId().isBlank() ? null
                : companyValidation.checkExist(RequestIds.parse(request.companyId(), messages));
        AccountingFirm firm = company == null ? currentFirm.require() : company.getAccountingFirm();
        requireMayEdit(company);
        String scopeKey = company == null ? DominioAccumulatorMapping.FIRM_SCOPE_KEY : company.getId().toString();
        if (repository.existsActive(firm.getId(), scopeKey, cfop)) {
            throw duplicate();
        }
        try {
            DominioAccumulatorMapping saved = repository.saveAndFlush(new DominioAccumulatorMapping(firm, company, cfop, code));
            changed(saved, "CREATED");
            return toDto(saved, true);
        } catch (DataIntegrityViolationException raced) {
            // two writes at once: the unique key lets one through (DOM-RN-29)
            throw duplicate();
        }
    }

    @Transactional
    public Accumulator update(String id, AccumulatorUpdate request) {
        DominioAccumulatorMapping mapping = editable(id);
        mapping.changeCode(checkCode(request.accumulatorCode()));
        DominioAccumulatorMapping saved = repository.save(mapping);
        changed(saved, "UPDATED");
        return toDto(saved, true);
    }

    @Transactional
    public void delete(String id) {
        DominioAccumulatorMapping mapping = editable(id);
        mapping.remove();
        repository.save(mapping);
        changed(mapping, "DELETED");
    }

    /** The active mapping of the caller's firm that the caller may change (404 otherwise, 403 for a firm mapping of a non-ADMIN). */
    private DominioAccumulatorMapping editable(String id) {
        UUID mappingId = RequestIds.parse(id, messages);
        DominioAccumulatorMapping mapping = repository.findActive(mappingId).orElseThrow(this::notFound);
        if (!tenantAccess.isSameFirm(mapping.getAccountingFirm().getId())) {
            throw notFound();
        }
        if (mapping.getCompany() != null) {
            tenantAccess.assertCompanyAccess(mapping.getCompany());
        }
        requireMayEdit(mapping.getCompany());
        return mapping;
    }

    /** DOM-RN-30: the firm's mappings are the ADMIN's. */
    private void requireMayEdit(Company company) {
        if (company == null && !isAdmin()) {
            String code = "error.dominioExport.accumulator.firm.admin.only";
            throw new ForbiddenException(code, messages.getMessage(code));
        }
    }

    private boolean isAdmin() {
        return currentUser.getCurrentUser().map(user -> user.getProfile() == UserProfileEnum.ADMIN).orElse(false);
    }

    private String checkCfop(String cfop) {
        String value = cfop == null ? null : cfop.strip();
        if (!EntryCfopResolver.isEntryCfop(value)) {
            String code = "error.dominioExport.accumulator.cfop.invalid";
            throw new BadRequestException(code, messages.getMessage(code), Map.of("invalidField", "entryCfop"));
        }
        return value;
    }

    private String checkCode(String accumulatorCode) {
        String value = accumulatorCode == null ? null : accumulatorCode.strip();
        if (value == null || !CODE.matcher(value).matches()) {
            String code = "error.dominioExport.accumulator.invalid";
            throw new BadRequestException(code, messages.getMessage(code), Map.of("invalidField", "accumulatorCode"));
        }
        return value;
    }

    private ConflictException duplicate() {
        String code = "error.dominioExport.accumulator.duplicate";
        return new ConflictException(code, messages.getMessage(code));
    }

    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException(NOT_FOUND, messages.getMessage(NOT_FOUND));
    }

    private static Accumulator toDto(DominioAccumulatorMapping mapping, boolean effective) {
        return new Accumulator(mapping.getId().toString(), mapping.getCompany() == null ? null : mapping.getCompany().getId().toString(),
                mapping.getScope(), mapping.getEntryCfop(), mapping.getAccumulatorCode(), effective);
    }

    private static void changed(DominioAccumulatorMapping mapping, String action) {
        log.info("dominio.accumulator.changed firmId={} companyId={} mappingId={} action={}", mapping.getAccountingFirm().getId(),
                mapping.getCompany() == null ? "FIRM" : mapping.getCompany().getId(), mapping.getId(), action);
    }
}
