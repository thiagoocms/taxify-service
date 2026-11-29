package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.subscription.CurrentPlans;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CompanyCertificateRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.RoutineGate;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Who the SEFAZ distributions serve (RN-19 of the capture; CTD-RN-01) - one rule for the NF-e
 * ({@link SefazDistScheduler}) and the CT-e ({@link SefazCteDistScheduler}): the companies not deleted of a firm the
 * {@link RoutineGate} lets through, whose firm holds an A1 of their CNPJ root, of a UF covered by
 * {@code sefaz.dist.ufs}, with the fiscal XML import and SEFAZ as a source on today's plan. A fixed number of queries,
 * whatever the number of firms and companies: the certificates, the firms' situation, the firms' companies and every
 * company's current plan, once each.
 */
public class SefazCaptureCandidates {

    private final CompanyCertificateRepository certificateRepository;
    private final CompanyRepository companyRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final SefazProperties properties;
    private final FirmAccessService firmAccessService;

    public SefazCaptureCandidates(CompanyCertificateRepository certificateRepository, CompanyRepository companyRepository,
                                  SubscriptionRepository subscriptionRepository, SefazProperties properties,
                                  FirmAccessService firmAccessService) {
        this.certificateRepository = certificateRepository;
        this.companyRepository = companyRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.properties = properties;
        this.firmAccessService = firmAccessService;
    }

    /**
     * @param routine the name of the routine for the {@link RoutineGate} ({@code sefaz}, {@code sefaz-cte})
     * @param today   the day of the plan
     */
    public List<Company> of(String routine, LocalDate today) {
        Map<UUID, Set<String>> rootsByFirm = certificateRepository.findAllWithCompany().stream()
                .map(CompanyCertificate::getCompany)
                .filter(company -> company.getAccountingFirm() != null && CompanyCertificateService.cnpjOf(company) != null)
                .collect(Collectors.groupingBy(company -> company.getAccountingFirm().getId(),
                        Collectors.mapping(company -> CompanyCertificateService.cnpjOf(company).substring(0, 8), Collectors.toSet())));
        // F1-RN-10: the capture stops for a blocked firm; the NSU stays as it was
        RoutineGate gate = firmAccessService.routineGate(routine).prefetch(rootsByFirm.keySet());
        Map<UUID, Set<String>> allowed = new LinkedHashMap<>();
        rootsByFirm.forEach((firmId, roots) -> {
            if (gate.allowsFirm(firmId)) {
                allowed.put(firmId, roots);
            }
        });
        gate.logSkipped();
        if (allowed.isEmpty()) {
            return List.of();
        }
        // by firm, each firm's companies by name (the order of the query)
        Map<UUID, List<Company>> companiesByFirm = companyRepository.findByAccountingFirm_IdInAndDeletedIsFalseOrderByNameAsc(allowed.keySet())
                .stream().collect(Collectors.groupingBy(company -> company.getAccountingFirm().getId()));
        CurrentPlans plans = CurrentPlans.of(subscriptionRepository.findCurrentPlanServices(today));
        return allowed.entrySet().stream()
                .flatMap(entry -> companiesByFirm.getOrDefault(entry.getKey(), List.of()).stream()
                        .filter(company -> {
                            String cnpj = CompanyCertificateService.cnpjOf(company);
                            return cnpj != null && entry.getValue().contains(cnpj.substring(0, 8));
                        }))
                .filter(company -> properties.coversUf(company.getUf()))
                .filter(company -> plans.importsFrom(company.getId(), PlanServiceEnum.SEFAZ_INTEGRATION))
                .toList();
    }
}
