package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.IssuePeriod;
import br.com.cshub.taxify.domain.subscription.CurrentPlans;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.dto.fiscalrule.FiscalXmlRectificationResultDTO;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlRectificationProperties;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.repository.ProductFiscalRuleRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.RoutineGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Component
public class FiscalXmlRectificationScheduler {

    private static final Logger log = LoggerFactory.getLogger(FiscalXmlRectificationScheduler.class);

    private final GoodsInvoiceRepository documentRepository;
    private final ProductFiscalRuleRepository ruleRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final FiscalXmlRectificationService rectificationService;
    private final FiscalXmlRectificationProperties properties;
    private final FirmAccessService firmAccessService;

    public FiscalXmlRectificationScheduler(GoodsInvoiceRepository documentRepository,
                                            ProductFiscalRuleRepository ruleRepository, SubscriptionRepository subscriptionRepository,
                                            FiscalXmlRectificationService rectificationService, FiscalXmlRectificationProperties properties,
                                            FirmAccessService firmAccessService) {
        this.firmAccessService = firmAccessService;
        this.subscriptionRepository = subscriptionRepository;
        this.documentRepository = documentRepository;
        this.ruleRepository = ruleRepository;
        this.rectificationService = rectificationService;
        this.properties = properties;
    }

    @Scheduled(cron = "${fiscal-xml.rectification.cron:0 3 * * * *}")
    public void rectifyAllCompanies() {
        if (!properties.isEnabled()) {
            return;
        }

        List<Company> companies = candidates();
        log.info("Starting scheduled fiscal XML rectification for {} companies", companies.size());

        for (Company company : companies) {
            try {
                rectifyCompany(company);
            } catch (Exception e) {
                log.warn("Scheduled fiscal XML rectification failed for company {}", company.getId(), e);
            }
        }
    }

    /**
     * Companies with rules (nothing to rectify without one) entitled today to the fiscal XML
     * import, whatever the source - SIEG, SEFAZ or both. A company whose SIEG import is incomplete is not held
     * back: documents SIEG counts that never become an NF-e here (a CT-e, a parse error) would hold it forever.
     */
    List<Company> candidates() {
        LocalDate today = LocalDate.now();
        // F1-RN-10 (decision 15): no automatic rectification for a blocked firm
        // a fixed number of queries, whatever the number of companies: the firms' situation and the plans, once each
        List<Company> withRules = ruleRepository.findCompaniesWithRules();
        RoutineGate gate = firmAccessService.routineGate("rectification").prefetch(withRules.stream()
                .map(company -> company.getAccountingFirm() == null ? null : company.getAccountingFirm().getId()).toList());
        List<Company> allowed = withRules.stream().filter(gate::allows).toList();
        gate.logSkipped();
        if (allowed.isEmpty()) {
            return List.of();
        }
        CurrentPlans plans = CurrentPlans.of(subscriptionRepository.findCurrentPlanServices(today));
        return allowed.stream()
                .filter(company -> plans.includes(company.getId(), PlanServiceEnum.FISCAL_XML_IMPORT))
                .toList();
    }

    private void rectifyCompany(Company company) {
        LocalDateTime from = LocalDateTime.now().minusDays(properties.getLookbackDays()).toLocalDate().atStartOfDay();
        LocalDateTime to = IssuePeriod.endExclusive(LocalDateTime.now().toLocalDate());

        // only goods invoices (NF-e, NFC-e) can be rectified - a CT-e would fail on every run
        List<GoodsInvoice> documents = documentRepository.findIssuedBetween(company.getId(), from, to);

        LocalDateTime rulesUpdatedAt = ruleRepository.findMaxLastModifiedDateByCompanyId(company.getId()).orElse(null);
        List<GoodsInvoice> needsCheck = documents.stream()
                .filter(GoodsInvoice::isRectifiable)
                .filter(document -> needsRectificationCheck(document, rulesUpdatedAt))
                .toList();

        int rectified = 0;
        int failed = 0;
        int withManual = 0;
        for (GoodsInvoice document : needsCheck) {
            try {
                FiscalXmlRectificationResultDTO result = rectificationService.rectify(document.getId());
                if (!result.correcoesAplicadas().isEmpty()) {
                    rectified++;
                }
                if (result.correcoesAplicadas().stream().anyMatch(text -> text.endsWith(FiscalXmlRectificationService.MANUAL_SUFFIX))) {
                    withManual++;
                }
            } catch (Exception e) {
                failed++;
                log.warn("Scheduled fiscal XML rectification failed for document {}", document.getId(), e);
            }
        }

        log.info("Fiscal XML rectification for company {}: {} of {} notes needed a check ({} already up to date), {} rectified, {} failed, withManual={}",
                company.getId(), needsCheck.size(), documents.size(), documents.size() - needsCheck.size(), rectified, failed, withManual);
    }

    private boolean needsRectificationCheck(GoodsInvoice document, LocalDateTime rulesUpdatedAt) {
        LocalDateTime lastChecked = document.getLastRectificationCheckedAt();
        return lastChecked == null || (rulesUpdatedAt != null && rulesUpdatedAt.isAfter(lastChecked));
    }
}
