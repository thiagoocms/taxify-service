package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.document.Document;
import br.com.cshub.taxify.enumerated.DocumentTypeEnum;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.enumerated.SyncNowNotApplicableReason;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.integration.nfse.AdnProperties;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.service.CompanyCertificateService;
import br.com.cshub.taxify.service.FirmIntegrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** SNA-RN-02, 05: each source applies with the schedulers' rule; otherwise the first reason, in the fixed order. */
class CaptureSourceEligibilityTest {

    private final SefazProperties sefaz = new SefazProperties();
    private final SefazCteProperties cte = new SefazCteProperties();
    private final AdnProperties adn = new AdnProperties();
    private final FiscalXmlSyncProperties sync = new FiscalXmlSyncProperties();
    private final CapturePriorityProperties priority = new CapturePriorityProperties();
    private final CaptureEntitlement entitlement = mock(CaptureEntitlement.class);
    private final CompanyCertificateService certificates = mock(CompanyCertificateService.class);
    private final FirmIntegrationService integrations = mock(FirmIntegrationService.class);
    private CaptureSourceEligibility eligibility;
    private Company alfa;

    @BeforeEach
    void setUp() {
        sefaz.setEnabled(true);
        cte.setEnabled(true);
        adn.setEnabled(true);
        sync.setEnabled(true);
        eligibility = new CaptureSourceEligibility(sefaz, cte, adn, sync, priority, entitlement, certificates, integrations);
        alfa = new Company(UUID.randomUUID());
        alfa.setDocument(new Document("11222333000181", DocumentTypeEnum.CNPJ));
        alfa.setUf("PE");
        alfa.setAccountingFirm(new AccountingFirm(UUID.randomUUID()));
        when(entitlement.entitled(any(), any())).thenReturn(true);
        when(certificates.resolve(alfa)).thenReturn(Optional.of(new CompanyCertificate()));
        when(integrations.getApiKey(alfa.getAccountingFirm().getId(), IntegrationType.SIEG)).thenReturn("chave-ficticia");
    }

    @Test
    void everythingAptAppliesEverywhere() {
        // CA-SNA-01
        assertThat(eligibility.sieg(alfa)).isEmpty();
        assertThat(eligibility.sefazNfe(alfa)).isEmpty();
        assertThat(eligibility.sefazCte(alfa)).isEmpty();
        assertThat(eligibility.adn(alfa)).isEmpty();
    }

    @Test
    void theSwitchesComeFirst() {
        cte.setEnabled(false);
        assertThat(eligibility.sefazNfe(alfa)).isEmpty();
        assertThat(eligibility.sefazCte(alfa)).contains(SyncNowNotApplicableReason.SOURCE_DISABLED);
        sefaz.setEnabled(false);
        adn.setEnabled(false);
        sync.setEnabled(false);
        when(entitlement.entitled(any(), any())).thenReturn(false);
        assertThat(List.of(eligibility.sieg(alfa), eligibility.sefazNfe(alfa), eligibility.adn(alfa)))
                .allSatisfy(reason -> assertThat(reason).contains(SyncNowNotApplicableReason.SOURCE_DISABLED));
    }

    @Test
    void outOfThePlanBeforeTheCertificate() {
        // CA-SNA-04: Beta without NFSE_NATIONAL_INTEGRATION
        when(entitlement.entitled(alfa.getId(), PlanServiceEnum.NFSE_NATIONAL_INTEGRATION)).thenReturn(false);
        when(certificates.resolve(alfa)).thenReturn(Optional.empty());
        assertThat(eligibility.adn(alfa)).contains(SyncNowNotApplicableReason.NOT_IN_PLAN);
        assertThat(eligibility.sefazNfe(alfa)).contains(SyncNowNotApplicableReason.NO_CERTIFICATE);
    }

    @Test
    void aUfOutsideTheCaptureIsItsOwnReason() {
        // CT-SNA-08: SP with sefaz.dist.ufs=PE
        sefaz.setUfs(List.of("PE"));
        alfa.setUf("SP");
        assertThat(eligibility.sefazNfe(alfa)).contains(SyncNowNotApplicableReason.UF_NOT_COVERED);
        assertThat(eligibility.sefazCte(alfa)).contains(SyncNowNotApplicableReason.UF_NOT_COVERED);
        assertThat(eligibility.adn(alfa)).isEmpty();
    }

    @Test
    void theHeadOfficeCertificateServesTheBranch() {
        // CT-SNA-09: no certificate of its own, the A1 of the same root 11222333 (resolve finds it in the firm)
        Company branch = new Company(UUID.randomUUID());
        branch.setDocument(new Document("11222333000262", DocumentTypeEnum.CNPJ));
        branch.setUf("PE");
        branch.setAccountingFirm(alfa.getAccountingFirm());
        when(certificates.resolve(branch)).thenReturn(Optional.of(new CompanyCertificate()));
        assertThat(eligibility.sefazNfe(branch)).isEmpty();
        assertThat(eligibility.adn(branch)).isEmpty();
    }

    @Test
    void withoutCnpjThereIsNoCertificateOfTheRoot() {
        alfa.setDocument(new Document("52998224725", DocumentTypeEnum.CPF));
        assertThat(eligibility.adn(alfa)).contains(SyncNowNotApplicableReason.NO_CERTIFICATE);
    }

    @Test
    void siegWithoutTheFirmsKeyHasNoCredential() {
        when(integrations.getApiKey(alfa.getAccountingFirm().getId(), IntegrationType.SIEG)).thenReturn(null);
        assertThat(eligibility.sieg(alfa)).contains(SyncNowNotApplicableReason.NO_CREDENTIAL);
        priority.setEnabled(false);
        assertThat(eligibility.sieg(alfa)).contains(SyncNowNotApplicableReason.SOURCE_DISABLED);
    }
}
