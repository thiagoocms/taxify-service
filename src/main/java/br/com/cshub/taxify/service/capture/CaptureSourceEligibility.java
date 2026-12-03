package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.enumerated.SyncNowNotApplicableReason;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.integration.nfse.AdnProperties;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.service.CompanyCertificateService;
import br.com.cshub.taxify.service.FirmIntegrationService;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * SNA-RN-02, 05: whether each source of "Sincronizar agora" applies to one company - the same rule as the schedulers
 * ({@code SefazCaptureCandidates}, {@code NfseAdnScheduler}, {@code FiscalXmlSyncScheduler}), for one company: the
 * routine's switch, today's plan ({@link CaptureEntitlement#entitled}, the schedulers' day), an A1 of the company or of
 * its CNPJ root in the firm ({@link CompanyCertificateService#resolve}) and, for the SEFAZ, the UF covered by
 * {@code sefaz.dist.ufs}. The firm's situation is checked before (a blocked firm refuses the whole request). Empty =
 * applies; otherwise the first reason that fails, in the order of {@link SyncNowNotApplicableReason}.
 */
@Component
public class CaptureSourceEligibility {

    private final SefazProperties sefazProperties;
    private final SefazCteProperties cteProperties;
    private final AdnProperties adnProperties;
    private final FiscalXmlSyncProperties syncProperties;
    private final CapturePriorityProperties priorityProperties;
    private final CaptureEntitlement entitlement;
    private final CompanyCertificateService certificateService;
    private final FirmIntegrationService firmIntegrationService;

    public CaptureSourceEligibility(SefazProperties sefazProperties, SefazCteProperties cteProperties,
                                    AdnProperties adnProperties, FiscalXmlSyncProperties syncProperties,
                                    CapturePriorityProperties priorityProperties, CaptureEntitlement entitlement,
                                    CompanyCertificateService certificateService,
                                    FirmIntegrationService firmIntegrationService) {
        this.sefazProperties = sefazProperties;
        this.cteProperties = cteProperties;
        this.adnProperties = adnProperties;
        this.syncProperties = syncProperties;
        this.priorityProperties = priorityProperties;
        this.entitlement = entitlement;
        this.certificateService = certificateService;
        this.firmIntegrationService = firmIntegrationService;
    }

    /** SIEG: CP-RN-17 #3 (capture and button switched on), #4 (plan) and the firm's API key. */
    public Optional<SyncNowNotApplicableReason> sieg(Company company) {
        if (!syncProperties.isEnabled() || !priorityProperties.isEnabled()) {
            return Optional.of(SyncNowNotApplicableReason.SOURCE_DISABLED);
        }
        if (!entitlement.entitled(company.getId(), PlanServiceEnum.SIEG_INTEGRATION)) {
            return Optional.of(SyncNowNotApplicableReason.NOT_IN_PLAN);
        }
        boolean credential = company.getAccountingFirm() != null
                && firmIntegrationService.getApiKey(company.getAccountingFirm().getId(), IntegrationType.SIEG) != null;
        return credential ? Optional.empty() : Optional.of(SyncNowNotApplicableReason.NO_CREDENTIAL);
    }

    /** SEFAZ NF-e: {@code sefaz.dist.enabled}, SEFAZ_INTEGRATION, A1 of the root, UF covered (CTD-RN-01). */
    public Optional<SyncNowNotApplicableReason> sefazNfe(Company company) {
        return sefaz(company, sefazProperties.isEnabled());
    }

    /** SEFAZ CT-e: the NF-e's rule and {@code TAXIFY_SEFAZ_CTE_ENABLED} (CTD-RN-01). */
    public Optional<SyncNowNotApplicableReason> sefazCte(Company company) {
        return sefaz(company, sefazProperties.isEnabled() && cteProperties.isEnabled());
    }

    /** ADN: {@code nfse.adn.enabled}, NFSE_NATIONAL_INTEGRATION and an A1 of the root (no UF). */
    public Optional<SyncNowNotApplicableReason> adn(Company company) {
        if (!adnProperties.isEnabled()) {
            return Optional.of(SyncNowNotApplicableReason.SOURCE_DISABLED);
        }
        if (!entitlement.entitled(company.getId(), PlanServiceEnum.NFSE_NATIONAL_INTEGRATION)) {
            return Optional.of(SyncNowNotApplicableReason.NOT_IN_PLAN);
        }
        return hasCertificate(company) ? Optional.empty() : Optional.of(SyncNowNotApplicableReason.NO_CERTIFICATE);
    }

    private Optional<SyncNowNotApplicableReason> sefaz(Company company, boolean enabled) {
        if (!enabled) {
            return Optional.of(SyncNowNotApplicableReason.SOURCE_DISABLED);
        }
        if (!entitlement.entitled(company.getId(), PlanServiceEnum.SEFAZ_INTEGRATION)) {
            return Optional.of(SyncNowNotApplicableReason.NOT_IN_PLAN);
        }
        if (!hasCertificate(company)) {
            return Optional.of(SyncNowNotApplicableReason.NO_CERTIFICATE);
        }
        return sefazProperties.coversUf(company.getUf()) ? Optional.empty()
                : Optional.of(SyncNowNotApplicableReason.UF_NOT_COVERED);
    }

    /** The schedulers' rule: an A1 of the company or of its CNPJ root in the firm (no CNPJ = none). */
    private boolean hasCertificate(Company company) {
        return CompanyCertificateService.cnpjOf(company) != null && certificateService.resolve(company).isPresent();
    }
}
