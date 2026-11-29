package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.enumerated.ApiKeyValidation;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.capture.CaptureEntitlement;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.TermsAcceptanceService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The firm's SIEG key as the NSU needs it (N2-RN-18, 21): whether it can be turned on ({@code PUT capture-providers}
 * with {@code mode=NSU}: no key = 409 {@code error.capture.nsu.credential.missing}, a key the SIEG refused = 409
 * {@code error.capture.nsu.credential.invalid}, a key not confirmed = on, with the warning {@code UNVERIFIED}), and the
 * console's checklist. Never reads the key itself out - only whether there is one and what the SIEG said of it.
 */
@Service
public class NsuCredentialService {

    static final String MISSING = "error.capture.nsu.credential.missing";
    static final String INVALID = "error.capture.nsu.credential.invalid";
    public static final String UNVERIFIED_WARNING = ApiKeyValidation.UNVERIFIED.name();

    /** The checklist codes (N2-RN-21). */
    public enum PreconditionCode { CREDENTIAL_OK, NOT_BLOCKED, TERMS_ACCEPTED, HAS_SIEG_COMPANIES }

    private final FirmIntegrationService integrations;
    private final FirmAccessService firmAccessService;
    private final TermsAcceptanceService termsService;
    private final CompanyRepository companyRepository;
    private final CaptureEntitlement entitlement;
    private final MessageService messageService;

    public NsuCredentialService(FirmIntegrationService integrations, FirmAccessService firmAccessService,
                                TermsAcceptanceService termsService, CompanyRepository companyRepository,
                                CaptureEntitlement entitlement, MessageService messageService) {
        this.integrations = integrations;
        this.firmAccessService = firmAccessService;
        this.termsService = termsService;
        this.companyRepository = companyRepository;
        this.entitlement = entitlement;
        this.messageService = messageService;
    }

    /** The key's situation (null = the firm never configured the SIEG). */
    @Transactional(readOnly = true)
    public NsuDTOs.Credential credentialOf(UUID firmId) {
        return integrations.find(firmId, IntegrationType.SIEG).map(NsuCredentialService::toCredential).orElse(null);
    }

    static NsuDTOs.Credential toCredential(FirmIntegration integration) {
        return new NsuDTOs.Credential(StringUtils.hasText(integration.getApiKey()),
                integration.getApiKeyValidation() == null ? null : integration.getApiKeyValidation().name(),
                integration.getApiKeyValidatedAt(), integration.getProviderDocuments());
    }

    /**
     * N2-RN-18 (a), before the NSU is turned on.
     *
     * @return the warning for the answer ({@code UNVERIFIED} when the SIEG never confirmed the key), or null
     */
    @Transactional(readOnly = true)
    public String requireUsable(UUID firmId) {
        Optional<FirmIntegration> integration = integrations.find(firmId, IntegrationType.SIEG);
        if (integration.isEmpty() || !StringUtils.hasText(integration.get().getApiKey())) {
            throw new ConflictException(MISSING, messageService.getMessage(MISSING));
        }
        ApiKeyValidation validation = integration.get().getApiKeyValidation();
        if (validation == ApiKeyValidation.INVALID) {
            throw new ConflictException(INVALID, messageService.getMessage(INVALID));
        }
        return validation == ApiKeyValidation.VALID ? null : UNVERIFIED_WARNING;
    }

    /** N2-RN-21: the console's checklist (a fixed number of queries). */
    @Transactional(readOnly = true)
    public List<NsuDTOs.Precondition> preconditions(UUID firmId, NsuDTOs.Credential credential) {
        boolean credentialOk = credential != null && credential.configured()
                && !ApiKeyValidation.INVALID.name().equals(credential.validation());
        boolean notBlocked = !firmAccessService.accessOf(firmId).readOnly();
        boolean termsAccepted = !termsService.pending(firmId);
        return List.of(new NsuDTOs.Precondition(PreconditionCode.CREDENTIAL_OK.name(), credentialOk),
                new NsuDTOs.Precondition(PreconditionCode.NOT_BLOCKED.name(), notBlocked),
                new NsuDTOs.Precondition(PreconditionCode.TERMS_ACCEPTED.name(), termsAccepted),
                new NsuDTOs.Precondition(PreconditionCode.HAS_SIEG_COMPANIES.name(), hasSiegCompanies(firmId)));
    }

    /** At least one active company of the firm with {@code SIEG_INTEGRATION} in its current plan (N2-RN-19). */
    private boolean hasSiegCompanies(UUID firmId) {
        List<Company> companies = companyRepository.findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc(firmId).stream()
                .filter(company -> !Boolean.FALSE.equals(company.getActive()))
                .toList();
        if (companies.isEmpty()) {
            return false;
        }
        Map<UUID, Set<PlanServiceEnum>> services = entitlement.currentServices(entitlement.schedulerToday());
        return companies.stream().anyMatch(company -> CaptureEntitlement.sieg(services.getOrDefault(company.getId(), Set.of())));
    }
}
