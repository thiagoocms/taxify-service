package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.AbstractCrudValidation;
import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.dominioexport.DominioAccumulatorMapping;
import br.com.cshub.taxify.domain.dominioexport.EntryCfopResolver;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.DominioAccumulatorMappingRepository;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Rules of the accumulator table (DOM-RN-28 to 30): CFOP of entry, numeric code, one mapping per CFOP and scope, the
 * firm's mappings for the ADMIN only, and a mapping of another firm - or of a company outside the portfolio - as a 404.
 */
@Component
public class DominioAccumulatorValidation extends AbstractCrudValidation<DominioAccumulatorMapping, UUID> {

    public static final String NOT_FOUND = "error.dominioExport.accumulator.not.found";
    private static final Pattern CODE = Pattern.compile("\\d{1,10}");

    private final DominioAccumulatorMappingRepository mappings;
    private final TenantAccessService tenantAccess;
    private final CurrentUserService currentUser;

    public DominioAccumulatorValidation(DominioAccumulatorMappingRepository repository, MessageService messageService,
                                        TenantAccessService tenantAccess, CurrentUserService currentUser) {
        super(repository, messageService);
        setMessageNotFound(NOT_FOUND);
        this.mappings = repository;
        this.tenantAccess = tenantAccess;
        this.currentUser = currentUser;
    }

    /** Who may see the mapping: its firm, and for a company mapping the user whose portfolio has the company. */
    public void checkVisible(DominioAccumulatorMapping mapping) {
        if (!tenantAccess.isSameFirm(mapping.getAccountingFirm().getId())) {
            throw notFound();
        }
        if (mapping.getCompany() != null) {
            tenantAccess.assertCompanyAccess(mapping.getCompany());
        }
    }

    /** {@link #checkVisible} plus DOM-RN-30: the firm's own mappings are the ADMIN's. */
    public void checkMayChange(DominioAccumulatorMapping mapping) {
        checkVisible(mapping);
        requireAdminForFirmScope(mapping);
    }

    @Override
    public DominioAccumulatorMapping checkExist(UUID id) {
        DominioAccumulatorMapping mapping = mappings.findActive(id).orElseThrow(this::notFound);
        checkVisible(mapping);
        return mapping;
    }

    @Override
    protected void checkOwnerFieldsToCreate(DominioAccumulatorMapping entity) {
        requireAdminForFirmScope(entity);
    }

    /** Update changes the code only: the CFOP and the scope are the mapping's identity. */
    @Override
    protected DominioAccumulatorMapping checkUpdateConsistence(UUID id, DominioAccumulatorMapping toUpdate) {
        DominioAccumulatorMapping current = checkExist(id);
        requireAdminForFirmScope(current);
        current.changeCode(toUpdate.getAccumulatorCode());
        return current;
    }

    @Override
    protected void checkMandatoryFields(DominioAccumulatorMapping entity) {
        if (!EntryCfopResolver.isEntryCfop(entity.getEntryCfop())) {
            throw invalid("error.dominioExport.accumulator.cfop.invalid", "entryCfop");
        }
        String code = entity.getAccumulatorCode();
        if (code == null || !CODE.matcher(code).matches()) {
            throw invalid("error.dominioExport.accumulator.invalid", "accumulatorCode");
        }
    }

    /** Only a new mapping (no id yet) can collide with another one; the unique key backs this up under a race. */
    @Override
    protected void checkValidationsExtras(DominioAccumulatorMapping entity) {
        if (entity.getId() == null && mappings.existsActive(entity.getAccountingFirm().getId(), entity.getScopeKey(), entity.getEntryCfop())) {
            throw duplicate();
        }
    }

    public ConflictException duplicate() {
        String code = "error.dominioExport.accumulator.duplicate";
        return new ConflictException(code, messageService.getMessage(code));
    }

    private void requireAdminForFirmScope(DominioAccumulatorMapping mapping) {
        if (mapping.getCompany() == null && !isAdmin()) {
            String code = "error.dominioExport.accumulator.firm.admin.only";
            throw new ForbiddenException(code, messageService.getMessage(code));
        }
    }

    private boolean isAdmin() {
        return currentUser.getCurrentUser().map(user -> user.getProfile() == UserProfileEnum.ADMIN).orElse(false);
    }

    private BadRequestException invalid(String code, String field) {
        return new BadRequestException(code, messageService.getMessage(code), Map.of("invalidField", field));
    }

    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException(NOT_FOUND, messageService.getMessage(NOT_FOUND));
    }
}
