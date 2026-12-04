package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.company.StateRegistration;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProvider;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry;
import br.com.cshub.taxify.domain.stateportal.StatePortalChannelRules;
import br.com.cshub.taxify.domain.subscription.CurrentPlans;
import br.com.cshub.taxify.enumerated.LinkedSyncStatus;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.enumerated.StatePortalChannelStatus;
import br.com.cshub.taxify.enumerated.StatePortalNotApplicableReason;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository.CompanyRow;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository.CoverageRow;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository.OutboundRow;
import br.com.cshub.taxify.repository.StatePortalLinkedRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The state portal facts of a firm's companies (spec 2026-12-04, PES-RN-02, 14, 15, 22), read with a fixed number of
 * queries whatever the number of companies: the companies (with the portfolio), their plans, the coverage, the outgoing
 * notes of the last 90 days and the linked list. Shared by the coverage list, the panel channel and the collector's plan.
 */
@Component
public class StatePortalScope {

    /** One model of a company. */
    public record ModelView(String model, StatePortalChannelStatus status, CoverageRow coverage, OutboundRow outbound,
                            long daysWithoutImport) {
    }

    /**
     * One company.
     *
     * @param provider          null = NOT_APPLICABLE ({@code reason})
     * @param stateRegistration the PE (provider UF) registration, only digits
     * @param linked            in the linked list; null when no list was read
     */
    public record CompanyView(CompanyRow row, StateOutboundProvider provider, StatePortalNotApplicableReason reason,
                              boolean inPlan, String stateRegistration, Boolean linked, StatePortalChannelStatus status,
                              List<ModelView> models) {

        public boolean applies() {
            return provider != null;
        }
    }

    /** The firm's snapshot; {@code linkedReadAt} = the last successful read of the list. */
    public record Snapshot(List<CompanyView> companies, LocalDateTime linkedReadAt, boolean linkedFresh, LocalDate today) {
    }

    private final StateOutboundProviderRegistry registry;
    private final StatePortalProperties properties;
    private final StatePortalCompanyRepository companyRepository;
    private final StatePortalLinkedRepository linkedRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final StatePortalOutboundCache outboundCache;
    private final Clock clock;

    public StatePortalScope(StateOutboundProviderRegistry registry, StatePortalProperties properties,
                            StatePortalCompanyRepository companyRepository, StatePortalLinkedRepository linkedRepository,
                            SubscriptionRepository subscriptionRepository, StatePortalOutboundCache outboundCache,
                            Clock clock) {
        this.registry = registry;
        this.properties = properties;
        this.companyRepository = companyRepository;
        this.linkedRepository = linkedRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.outboundCache = outboundCache;
        this.clock = clock;
    }

    /**
     * @param portfolioUserId not null = only that user's portfolio
     * @param onlyCompanies   not null = only these (the panel's page)
     */
    public Snapshot load(UUID firmId, UUID portfolioUserId, Set<UUID> onlyCompanies) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        List<CompanyRow> rows = companyRepository.companies(firmId, portfolioUserId).stream()
                .filter(row -> portfolioUserId == null || row.inPortfolio())
                .filter(row -> onlyCompanies == null || onlyCompanies.contains(row.companyId())).toList();
        if (rows.isEmpty()) {
            return new Snapshot(List.of(), null, false, today);
        }
        List<UUID> ids = rows.stream().map(CompanyRow::companyId).toList();
        CurrentPlans plans = CurrentPlans.of(subscriptionRepository.findCurrentPlanServicesOfFirm(today, firmId));
        Map<String, CoverageRow> coverage = companyRepository.coverage(ids);
        Map<String, OutboundRow> outbound = outboundCache.outbound(firmId, ids, today,
                StatePortalChannelRules.RECENT_EMISSION_DAYS);
        Optional<StatePortalLinkedRepository.SyncRow> sync = linkedRepository.sync(firmId);
        LocalDateTime readAt = sync.map(StatePortalLinkedRepository.SyncRow::readAt).orElse(null);
        boolean fresh = readAt != null && readAt.isAfter(now.minusHours(properties.getLinked().getValidHours()));
        Set<UUID> linked = readAt == null ? Set.of() : linkedRepository.linkedCompanies(firmId);
        List<CompanyView> views = new ArrayList<>(rows.size());
        for (CompanyRow row : rows) {
            views.add(view(row, plans, coverage, outbound, readAt == null ? null : linked.contains(row.companyId()),
                    fresh, today));
        }
        return new Snapshot(views, readAt, fresh, today);
    }

    private CompanyView view(CompanyRow row, CurrentPlans plans, Map<String, CoverageRow> coverage,
                             Map<String, OutboundRow> outbound, Boolean linked, boolean fresh, LocalDate today) {
        StateOutboundProviderRegistry.Resolution resolution = registry.resolve(row.uf());
        boolean inPlan = plans.includes(row.companyId(), PlanServiceEnum.FISCAL_XML_IMPORT);
        if (!resolution.applies()) {
            return new CompanyView(row, null, resolution.reason(), inPlan, null, linked,
                    StatePortalChannelStatus.NOT_APPLICABLE, List.of());
        }
        StateOutboundProvider provider = resolution.provider();
        String ie = stateRegistration(row.stateRegistration(), provider.uf());
        boolean notLinked = fresh && Boolean.FALSE.equals(linked);
        List<ModelView> models = new ArrayList<>();
        List<StatePortalChannelStatus> statuses = new ArrayList<>();
        for (String model : new TreeSet<>(provider.models())) {
            String key = StatePortalCompanyRepository.key(row.companyId(), model);
            CoverageRow cov = coverage.get(key);
            OutboundRow out = outbound.get(key);
            StatePortalChannelStatus status = StatePortalChannelRules.status(new StatePortalChannelRules.Facts(notLinked,
                    cov == null ? null : cov.coveredUntil(), out == null ? null : out.lastIssueDate()), today,
                    properties.getReminderDays());
            models.add(new ModelView(model, status, cov, out,
                    StatePortalChannelRules.daysWithoutImport(cov == null ? null : cov.coveredUntil(), today)));
            statuses.add(status);
        }
        return new CompanyView(row, provider, null, inPlan, ie, linked, StatePortalChannelRules.worst(statuses), models);
    }

    /** The company's registration of the UF, only digits (the first one when there are several). */
    static String stateRegistration(String raw, String uf) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        for (StateRegistration registration : StateRegistration.parse(raw)) {
            boolean ofUf = registration.getUf() == null || uf.equalsIgnoreCase(registration.getUf().strip());
            String digits = registration.getNumber() == null ? "" : registration.getNumber().replaceAll("\\D", "");
            if (ofUf && !digits.isEmpty()) {
                return digits;
            }
        }
        return null;
    }

    public static boolean linkedBlocked(String status) {
        return LinkedSyncStatus.BLOCKED.name().equals(status);
    }
}
