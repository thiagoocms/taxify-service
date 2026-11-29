package br.com.cshub.taxify.service.taxifybilling;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.platformplan.FirmPlanAssignment;
import br.com.cshub.taxify.domain.platformplan.PlanQuote;
import br.com.cshub.taxify.domain.platformplan.PlanQuoteCalculator;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms;
import br.com.cshub.taxify.domain.platformplan.PlatformPlan;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.dto.platformplan.PlanLimitsDTO;
import br.com.cshub.taxify.dto.taxifybilling.PlanCardDTO;
import br.com.cshub.taxify.dto.taxifybilling.PlanShowcaseDTO;
import br.com.cshub.taxify.enumerated.PlanFeature;
import br.com.cshub.taxify.enumerated.PlanVersionStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.mapper.PlatformPlanMapper;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FirmPlanAssignmentRepository;
import br.com.cshub.taxify.repository.PlatformPlanFirmRepository;
import br.com.cshub.taxify.repository.PlatformPlanRepository;
import br.com.cshub.taxify.repository.PlatformPlanVersionRepository;
import br.com.cshub.taxify.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The plan showcase (CC-RN-03) and the quotes for a firm's usage (CC-RN-01d):
 * <ul>
 *   <li>a firm sees the active plans with a PUBLISHED version that are PUBLIC or PRIVATE offered to it - another firm's
 *       private plan never appears, and its id is 404 {@code error.billing.plan.not.found};</li>
 *   <li>the quote counts the companies in use (F1-RN-10a) or the simulated {@code companies} (1 to 100000);</li>
 *   <li>the platform's preview shows what a firm (or any firm, without {@code firmId}) would see, optionally with the
 *       DRAFT versions.</li>
 * </ul>
 * A fixed number of queries whatever the size of the catalog: plans, private plans of the firm, versions (tiers and
 * modules by subselect) and the two counts. Nothing here changes a firm's access (CA-02d).
 */
@Service
public class PlanShowcaseService {

    public static final String PLAN_NOT_FOUND = "error.billing.plan.not.found";
    public static final String PLAN_UNAVAILABLE = "error.billing.plan.unavailable";
    static final String COMPANIES_INVALID = "error.billing.companies.invalid";
    static final String FIRM_INVALID = "error.platform.plan.firm.invalid";
    static final int MAX_SIMULATED_COMPANIES = 100_000;

    /** A plan on sale and the version the card shows. */
    public record Offer(PlatformPlan plan, PlatformPlanVersion version) {
    }

    private final PlatformPlanRepository planRepository;
    private final PlatformPlanVersionRepository versionRepository;
    private final PlatformPlanFirmRepository planFirmRepository;
    private final AccountingFirmRepository firmRepository;
    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;
    private final PlanQuoteTexts texts;
    private final MessageService messageService;
    private final FirmPlanAssignmentRepository assignmentRepository;

    public PlanShowcaseService(PlatformPlanRepository planRepository, PlatformPlanVersionRepository versionRepository,
                               PlatformPlanFirmRepository planFirmRepository, AccountingFirmRepository firmRepository,
                               CompanyRepository companyRepository, UserRepository userRepository, PlanQuoteTexts texts,
                               MessageService messageService, FirmPlanAssignmentRepository assignmentRepository) {
        this.assignmentRepository = assignmentRepository;
        this.planRepository = planRepository;
        this.versionRepository = versionRepository;
        this.planFirmRepository = planFirmRepository;
        this.firmRepository = firmRepository;
        this.companyRepository = companyRepository;
        this.userRepository = userRepository;
        this.texts = texts;
        this.messageService = messageService;
    }

    /** {@code GET /billing-taxify/plans} for the logged-in user's firm. */
    @Transactional(readOnly = true)
    public PlanShowcaseDTO forFirm(UUID firmId, Integer companies) {
        Integer simulated = checkCompanies(companies);
        PlanShowcaseDTO.Usage usage = usageOf(firmId, simulated);
        return new PlanShowcaseDTO(usage, cards(offers(firmId, false), usage, false, currentPlanOf(firmId)));
    }

    /** {@code GET /platform/plans/preview}: as that firm would see it (any firm without {@code firmId}). */
    @Transactional(readOnly = true)
    public PlanShowcaseDTO preview(UUID firmId, boolean includeDrafts, Integer companies) {
        Integer simulated = checkCompanies(companies);
        if (firmId != null && firmRepository.findFirstByIdAndDeletedIsFalse(firmId).isEmpty()) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("firmId", firmId);
            throw new BadRequestException(FIRM_INVALID, messageService.getMessage(FIRM_INVALID), extras);
        }
        PlanShowcaseDTO.Usage usage = firmId == null
                ? new PlanShowcaseDTO.Usage(simulated == null ? 0 : simulated, 0)
                : usageOf(firmId, simulated);
        return new PlanShowcaseDTO(usage, cards(offers(firmId, includeDrafts), usage, true, currentPlanOf(firmId)));
    }

    /**
     * The plan a firm asks for (CC-RN-04): 404 when it doesn't exist, was deleted or is another firm's private plan;
     * 400 {@code plan.unavailable} when it is off sale or has no published version.
     */
    @Transactional(readOnly = true)
    public Offer offerFor(UUID firmId, UUID planId) {
        PlatformPlan plan = planRepository.findFirstByIdAndDeletedIsFalse(planId)
                .filter(found -> found.isPublic() || planFirmRepository.plansOf(firmId).contains(found.getId()))
                .orElseThrow(() -> new ResourceNotFoundException(PLAN_NOT_FOUND, messageService.getMessage(PLAN_NOT_FOUND)));
        PlatformPlanVersion published = versionRepository.findFirstByPlanIdAndStatus(planId, PlanVersionStatus.PUBLISHED)
                .filter(version -> plan.isActive())
                .orElseThrow(this::unavailable);
        // tiers and modules loaded here, inside the transaction: the caller quotes it after the commit
        published.terms();
        return new Offer(plan, published);
    }

    public BadRequestException unavailable() {
        return new BadRequestException(PLAN_UNAVAILABLE, messageService.getMessage(PLAN_UNAVAILABLE));
    }

    /** Companies in use (F1-RN-10a) and users of the firm. */
    public PlanShowcaseDTO.Usage usageOf(UUID firmId, Integer simulatedCompanies) {
        long companies = simulatedCompanies != null ? simulatedCompanies : companyRepository.countInUseByFirm(firmId);
        return new PlanShowcaseDTO.Usage(companies, userRepository.countByAccountingFirm_IdAndDeletedIsFalse(firmId));
    }

    /** The quote of an offer for a count of companies; empty with TO_DEFINE or above the limit. */
    public Optional<PlanQuote> quote(Offer offer, long companies) {
        return PlanQuoteCalculator.quote(offer.version().getNumber(), offer.version().terms(), companies);
    }

    private List<Offer> offers(UUID firmId, boolean includeDrafts) {
        Set<UUID> privateForFirm = firmId == null ? Set.of() : planFirmRepository.plansOf(firmId);
        List<PlatformPlan> plans = planRepository.findCatalog().stream()
                .filter(PlatformPlan::isActive)
                .filter(plan -> plan.isPublic() || privateForFirm.contains(plan.getId()))
                .toList();
        if (plans.isEmpty()) {
            return List.of();
        }
        EnumSet<PlanVersionStatus> statuses = includeDrafts
                ? EnumSet.of(PlanVersionStatus.PUBLISHED, PlanVersionStatus.DRAFT) : EnumSet.of(PlanVersionStatus.PUBLISHED);
        Map<UUID, PlatformPlanVersion> shown = new HashMap<>();
        for (PlatformPlanVersion version : versionRepository.findByPlansAndStatuses(plans.stream().map(PlatformPlan::getId).toList(),
                statuses)) {
            // with the drafts, the draft is what the plan will look like: it wins over the published one
            shown.merge(version.getPlanId(), version, (a, b) -> a.isDraft() ? a : b);
        }
        return plans.stream().filter(plan -> shown.containsKey(plan.getId()))
                .map(plan -> new Offer(plan, shown.get(plan.getId())))
                .toList();
    }

    /** VP-RN-15: the plan assigned to the firm now (its card gets the "Seu plano" seal); null without one or firm. */
    private UUID currentPlanOf(UUID firmId) {
        return firmId == null ? null
                : assignmentRepository.findCurrent(firmId).map(FirmPlanAssignment::getPlanId).orElse(null);
    }

    private List<PlanCardDTO> cards(List<Offer> offers, PlanShowcaseDTO.Usage usage, boolean preview, UUID currentPlanId) {
        return offers.stream().map(offer -> card(offer, usage, preview, currentPlanId)).toList();
    }

    private PlanCardDTO card(Offer offer, PlanShowcaseDTO.Usage usage, boolean preview, UUID currentPlanId) {
        PlatformPlan plan = offer.plan();
        PlatformPlanVersion version = offer.version();
        PlanVersionTerms terms = version.terms();
        PlanCardDTO.Quote quote = quote(offer, usage.companiesInUse())
                .map(found -> new PlanCardDTO.Quote(found.companiesCounted(),
                        found.tier() == null ? null : new PlanCardDTO.TierRange(found.tier().fromCompanies(), found.tier().toCompanies()),
                        found.monthlyAmount(), found.annualAmount(), texts.memory(found)))
                .orElse(null);
        List<PlanCardDTO.Module> modules = terms.modules().stream()
                .sorted(Comparator.comparingInt(Enum::ordinal))
                .map(module -> new PlanCardDTO.Module(module.name(), label(module)))
                .toList();
        return new PlanCardDTO(plan.getId(), plan.getCode(), plan.getName(), plan.getDescription(), version.getNumber(),
                terms.priceStatus(), terms.pricingModel(), new PlanLimitsDTO(terms.maxCompanies(), terms.maxUsers()), modules,
                terms.tiered() ? PlatformPlanMapper.tiers(terms) : null, terms.annualEnabled(), terms.annualDiscountPercent(),
                terms.fitsUsage(usage.companiesInUse(), usage.usersInUse()), quote,
                preview ? plan.getVisibility() : null, preview ? version.getStatus() : null,
                plan.getId().equals(currentPlanId), version.getId());
    }

    private String label(PlanFeature feature) {
        return messageService.getMessage("plan.feature." + feature.name());
    }

    private Integer checkCompanies(Integer companies) {
        if (companies != null && (companies < 1 || companies > MAX_SIMULATED_COMPANIES)) {
            throw new BadRequestException(COMPANIES_INVALID, messageService.getMessage(COMPANIES_INVALID));
        }
        return companies;
    }
}
