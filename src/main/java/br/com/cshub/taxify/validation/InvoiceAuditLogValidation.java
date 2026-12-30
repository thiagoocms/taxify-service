package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.AbstractCrudValidation;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.invoice.InvoiceAuditLog;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.mapper.InvoiceAuditLogMapper;
import br.com.cshub.taxify.repository.InvoiceAuditLogRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;

@Component
public class InvoiceAuditLogValidation extends AbstractCrudValidation<InvoiceAuditLog, UUID> {

    private final InvoiceAuditLogMapper mapper;
    private final UserValidation userValidation;
    private final CompanyValidation companyValidation;
    private final TenantAccessService tenantAccessService;
    private final CurrentUserService currentUserService;

    @Autowired
    public InvoiceAuditLogValidation(InvoiceAuditLogMapper mapper, InvoiceAuditLogRepository repository, MessageService messageService, UserValidation userValidation, CompanyValidation companyValidation, TenantAccessService tenantAccessService, CurrentUserService currentUserService) {
        super(repository, messageService);
        this.currentUserService = currentUserService;
        this.userValidation = userValidation;
        this.companyValidation = companyValidation;
        this.tenantAccessService = tenantAccessService;
        setMessageNotFound("error.invoice.audit.log.not.found");
        this.mapper = mapper;
    }

    @Override
    public InvoiceAuditLog checkExist(UUID id) {
        InvoiceAuditLog log = super.checkExist(id);
        tenantAccessService.assertCompanyAccess(log.getCompany());
        return log;
    }

    @Override
    protected void checkOwnerFieldsToCreate(InvoiceAuditLog entity) {
        checkNotSystemStatus(entity);
        entity.setId(null);
        entity.setDeleted(false);
        // the author is whoever is logged in - never what the request says
        entity.setUser(currentUserService.getCurrentUser().orElse(null));
    }

    @Override
    protected InvoiceAuditLog checkUpdateConsistence(UUID id, InvoiceAuditLog toUpdateEntity) {
        checkNotSystemStatus(toUpdateEntity);
        if (Objects.isNull(id) || Objects.isNull(toUpdateEntity.getId())) {
            throw new BadRequestException("error.generic.bad.request", messageService.getMessage("error.generic.bad.request"));
        }

        if (id.compareTo(toUpdateEntity.getId()) != 0) {
            throw new BadRequestException("error.generic.bad.request", messageService.getMessage("error.generic.bad.request"));
        }

        var persistedEntity = checkExist(id);

        mapper.merge(toUpdateEntity, persistedEntity);

        return persistedEntity;
    }

    @Override
    public InvoiceAuditLog checkRelations(InvoiceAuditLog toPersistEntity) {
        checkCompany(toPersistEntity);
        return toPersistEntity;
    }

    public InvoiceAuditLog checkUser(InvoiceAuditLog toPersistEntity) {
        if (Objects.isNull(toPersistEntity.getUser())) {
            return toPersistEntity;
        }

        if (Objects.isNull(toPersistEntity.getUser().getId())) {

            toPersistEntity.setUser(null);
            return toPersistEntity;
        }

        var rel = this.userValidation.checkExist(toPersistEntity.getUser().getId());

        toPersistEntity.setUser(rel);

        return toPersistEntity;
    }

    /** MR-RN-32: the statuses of the manual rectification are recorded only by the system - the manual log never takes them. */
    private void checkNotSystemStatus(InvoiceAuditLog entity) {
        if (entity.getStatus() != null && entity.getStatus().isSystemOnly()) {
            throw new BadRequestException("error.auditLog.status.system", messageService.getMessage("error.auditLog.status.system"));
        }
    }

    public InvoiceAuditLog checkCompany(InvoiceAuditLog toPersistEntity) {
        if (Objects.isNull(toPersistEntity.getCompany())) {
            return toPersistEntity;
        }

        if (Objects.isNull(toPersistEntity.getCompany().getId())) {

            toPersistEntity.setCompany(null);
            return toPersistEntity;
        }

        var rel = this.companyValidation.checkExist(toPersistEntity.getCompany().getId());

        toPersistEntity.setCompany(rel);

        return toPersistEntity;
    }
}
