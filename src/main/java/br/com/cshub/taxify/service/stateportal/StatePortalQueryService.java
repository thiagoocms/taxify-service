package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.stateportal.CollectionPlanner;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry;
import br.com.cshub.taxify.domain.stateportal.StatePortalChannelRules;
import br.com.cshub.taxify.domain.stateportal.StatePortalImportTotals;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CoverageCompany;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CoverageModel;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CoveragePage;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.ImportHistoryItem;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.ImportHistoryPage;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.LastImport;
import br.com.cshub.taxify.enumerated.CollectionDayStatus;
import br.com.cshub.taxify.enumerated.CollectionRunType;
import br.com.cshub.taxify.enumerated.StatePortalChannelStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.StatePortalCollectorRepository;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository;
import br.com.cshub.taxify.repository.StatePortalImportRepository;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.text.Collator;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The reads of the state portal capture (spec 2026-12-04): the coverage list (6.2), the import history (6.3), the
 * firm's last import banner (PES-RN-28) and the panel channel (6.4). A fixed number of queries per call.
 */
@Service
public class StatePortalQueryService {

    public static final int MAX_COVERAGE_SIZE = 200;
    public static final int MAX_HISTORY_SIZE = 100;

    /** The panel channel of a company (6.4). */
    public record ChannelView(StatePortalChannelStatus status, String reason, String providerKey, String mode,
                              LocalDate coveredUntil, Long daysWithoutImport) {
    }

    private final StatePortalAccess access;
    private final StateOutboundProviderRegistry registry;
    private final StatePortalProperties properties;
    private final StatePortalScope scope;
    private final StatePortalImportRepository importRepository;
    private final StatePortalCollectorRepository collectorRepository;
    private final CurrentUserService currentUserService;
    private final TenantAccessService tenantAccess;
    private final MessageService messageService;
    private final ObjectMapper json;
    private final Clock clock;

    public StatePortalQueryService(StatePortalAccess access, StateOutboundProviderRegistry registry,
                                   StatePortalProperties properties, StatePortalScope scope,
                                   StatePortalImportRepository importRepository,
                                   StatePortalCollectorRepository collectorRepository, CurrentUserService currentUserService,
                                   TenantAccessService tenantAccess, MessageService messageService, ObjectMapper json,
                                   Clock clock) {
        this.access = access;
        this.registry = registry;
        this.properties = properties;
        this.scope = scope;
        this.importRepository = importRepository;
        this.collectorRepository = collectorRepository;
        this.currentUserService = currentUserService;
        this.tenantAccess = tenantAccess;
        this.messageService = messageService;
        this.json = json;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 6.2

    public CoveragePage coverage(String uf, String statusValue, String model, UUID companyId, Integer page, Integer size) {
        UUID firmId = firm();
        access.requireImport(firmId);
        String providerUf = registry.byUf(uf).map(p -> p.uf()).orElseThrow(() -> new ResourceNotFoundException(
                "error.stateportal.provider.not.found", messageService.getMessage("error.stateportal.provider.not.found")));
        int p = page == null ? 0 : page;
        int s = size == null ? 50 : size;
        if (p < 0 || s < 1 || s > MAX_COVERAGE_SIZE || (model != null && !model.isBlank() && !Set.of("55", "65").contains(model))) {
            throw badRequest();
        }
        StatePortalChannelStatus status = parseStatus(statusValue);
        UUID restricted = tenantAccess.getRestrictedUserId().orElse(null);
        StatePortalScope.Snapshot snapshot = scope.load(firmId, restricted, companyId == null ? null : Set.of(companyId));
        if (companyId != null && snapshot.companies().isEmpty()) {
            throw new ResourceNotFoundException("error.Company.not.found", messageService.getMessage("error.Company.not.found"));
        }
        boolean collector = access.collectorEnabledFor(firmId);
        Map<String, Map<LocalDate, CollectionPlanner.DayRow>> days = collector ? dayRows(firmId, snapshot.today()) : Map.of();
        List<CoverageCompany> all = new ArrayList<>();
        for (StatePortalScope.CompanyView company : snapshot.companies()) {
            CoverageCompany dto = toDto(company, providerUf, model, days, collector, snapshot.today());
            if (dto != null) {
                all.add(dto);
            }
        }
        Map<String, Long> summary = new LinkedHashMap<>();
        for (StatePortalChannelStatus value : List.of(StatePortalChannelStatus.NEVER_IMPORTED, StatePortalChannelStatus.STALE,
                StatePortalChannelStatus.COVERED, StatePortalChannelStatus.NO_RECENT_EMISSION, StatePortalChannelStatus.NOT_LINKED)) {
            summary.put(value.name(), all.stream().filter(c -> c.status().equals(value.name())).count());
        }
        List<CoverageCompany> filtered = all.stream()
                .filter(c -> status == null ? !StatePortalChannelStatus.NOT_APPLICABLE.name().equals(c.status())
                        : status.name().equals(c.status()))
                .sorted(order()).toList();
        int from = Math.min(filtered.size(), p * s);
        int to = Math.min(filtered.size(), from + s);
        return new CoveragePage(summary, filtered.subList(from, to), p, s, filtered.size(),
                collector ? lastImport(firmId) : null);
    }

    private CoverageCompany toDto(StatePortalScope.CompanyView company, String providerUf, String model,
                                  Map<String, Map<LocalDate, CollectionPlanner.DayRow>> days, boolean collector,
                                  LocalDate today) {
        if (!company.applies()) {
            return new CoverageCompany(company.row().companyId(), company.row().name(), company.row().cnpj(), null,
                    StatePortalChannelStatus.NOT_APPLICABLE.name(), company.reason().name(), List.of(), company.linked(), null);
        }
        if (!providerUf.equals(company.provider().uf())) {
            return null;
        }
        List<CoverageModel> models = new ArrayList<>();
        List<StatePortalChannelStatus> statuses = new ArrayList<>();
        int pendingTotal = 0;
        for (StatePortalScope.ModelView view : company.models()) {
            if (model != null && !model.isBlank() && !model.equals(view.model())) {
                continue;
            }
            Map<LocalDate, CollectionPlanner.DayRow> rows =
                    days.getOrDefault(StatePortalCompanyRepository.key(company.row().companyId(), view.model()), Map.of());
            // a model the company does not issue has no pending day (the same rule as the plan)
            boolean collected = collector && (view.outbound() != null || view.coverage() != null || !rows.isEmpty());
            int[] counts = collected ? counts(rows, today) : null;
            Integer pending = counts == null ? null : counts[0];
            pendingTotal += pending == null ? 0 : pending;
            models.add(new CoverageModel(view.model(), view.status().name(),
                    view.coverage() == null ? null : view.coverage().coveredFrom(),
                    view.coverage() == null ? null : view.coverage().coveredUntil(), view.daysWithoutImport(),
                    offset(view.coverage() == null ? null : view.coverage().lastImportAt()),
                    view.coverage() == null ? 0 : view.coverage().documents(),
                    offset(view.outbound() == null ? null : view.outbound().lastIssueDate()), pending,
                    counts == null ? null : counts[1]));
            statuses.add(view.status());
        }
        return new CoverageCompany(company.row().companyId(), company.row().name(), company.row().cnpj(),
                company.stateRegistration(), StatePortalChannelRules.worst(statuses).name(), null, models, company.linked(),
                collector ? pendingTotal : null);
    }

    /** The cursor rows of the firm inside the initial load window, by company and model. */
    private Map<String, Map<LocalDate, CollectionPlanner.DayRow>> dayRows(UUID firmId, LocalDate today) {
        Map<String, Map<LocalDate, CollectionPlanner.DayRow>> rows = new HashMap<>();
        for (StatePortalCollectorRepository.DayRow row : collectorRepository.days(firmId,
                today.minusDays(properties.getCollector().getInitialLoadDays()))) {
            rows.computeIfAbsent(StatePortalCompanyRepository.key(row.companyId(), row.model()), k -> new HashMap<>())
                    .put(row.day(), new CollectionPlanner.DayRow(row.status(), row.granularity()));
        }
        return rows;
    }

    /** PES-RN-28: PENDING days before today (inside the window) and TOO_MANY_RESULTS days of a company and model. */
    private int[] counts(Map<LocalDate, CollectionPlanner.DayRow> rows, LocalDate today) {
        CollectionPlanner.Plan plan = CollectionPlanner.plan(rows, today, properties.getCollector().getInitialLoadDays(), 0,
                CollectionRunType.MAIN);
        int tooMany = (int) rows.values().stream().filter(r -> r.status() == CollectionDayStatus.TOO_MANY_RESULTS).count();
        return new int[]{plan.pendingDays(), tooMany};
    }

    private static Comparator<CoverageCompany> order() {
        Collator collator = Collator.getInstance(Locale.forLanguageTag("pt-BR"));
        collator.setStrength(Collator.PRIMARY);
        return Comparator.comparingInt((CoverageCompany c) -> StatePortalChannelStatus.valueOf(c.status()).listOrder())
                .thenComparing(c -> -c.models().stream().mapToLong(CoverageModel::daysWithoutImport).max().orElse(0))
                .thenComparing(c -> c.companyName() == null ? "" : c.companyName(), collator);
    }

    /** PES-RN-28: the firm's last productive run and the yellow banner after {@code STALE_HOURS} without importing. */
    public LastImport lastImport(UUID firmId) {
        int staleHours = properties.getCollector().getStaleHours();
        Optional<LocalDateTime> last = collectorRepository.lastProductiveRunAt(firmId);
        if (last.isEmpty()) {
            return new LastImport(null, null, false, staleHours);
        }
        long hours = Math.max(0, ChronoUnit.HOURS.between(last.get(), LocalDateTime.now(clock)));
        return new LastImport(offset(last.get()), hours, hours > staleHours, staleHours);
    }

    // ------------------------------------------------------------------ 6.3

    public ImportHistoryPage imports(Integer page, Integer size) {
        UUID firmId = firm();
        access.requireImport(firmId);
        int p = page == null ? 0 : page;
        int s = size == null ? 20 : size;
        if (p < 0 || s < 1 || s > MAX_HISTORY_SIZE) {
            throw badRequest();
        }
        UUID userId = tenantAccess.getRestrictedUserId().orElse(null);
        List<ImportHistoryItem> content = importRepository.page(firmId, userId, p, s).stream()
                .map(row -> new ImportHistoryItem(row.id(), offset(row.createdAt()), row.userName(), row.files(),
                        totals(row.totals()), row.collectionRunId())).toList();
        return new ImportHistoryPage(content, p, s, importRepository.count(firmId, userId));
    }

    // ------------------------------------------------------------------ 6.4

    /**
     * The panel channel of the page's companies of one firm (never on the platform view, F1-RN-15); empty when the import
     * is off for the firm. {@code companyIds} null = every company of the firm.
     */
    public Map<UUID, ChannelView> channels(UUID firmId, Set<UUID> companyIds) {
        Map<UUID, ChannelView> result = new HashMap<>();
        if (firmId == null || (companyIds != null && companyIds.isEmpty()) || !access.importEnabledFor(firmId)) {
            return result;
        }
        for (StatePortalScope.CompanyView company : scope.load(firmId, null, companyIds).companies()) {
            if (!company.applies()) {
                result.put(company.row().companyId(), new ChannelView(StatePortalChannelStatus.NOT_APPLICABLE,
                        company.reason().name(), null, null, null, null));
                continue;
            }
            StatePortalScope.ModelView worst = company.models().stream()
                    .max(Comparator.comparingInt(m -> m.status().severity())).orElse(null);
            LocalDate coveredUntil = worst == null || worst.coverage() == null ? null : worst.coverage().coveredUntil();
            result.put(company.row().companyId(), new ChannelView(company.status(), null, company.provider().providerKey(),
                    company.provider().mode().name(), coveredUntil, coveredUntil == null ? null : worst.daysWithoutImport()));
        }
        return result;
    }

    public boolean channelShown(UUID firmId) {
        return firmId != null && access.importEnabledFor(firmId);
    }

    // ------------------------------------------------------------------ helpers

    private StatePortalImportTotals totals(String value) {
        if (value == null || value.isBlank()) {
            return StatePortalImportTotals.ZERO;
        }
        try {
            return json.readValue(value, StatePortalImportTotals.class);
        } catch (RuntimeException e) {
            return StatePortalImportTotals.ZERO;
        }
    }

    private StatePortalChannelStatus parseStatus(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return StatePortalChannelStatus.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw badRequest();
        }
    }

    private UUID firm() {
        return currentUserService.getCurrentUser().orElseThrow().getAccountingFirm().getId();
    }

    private BadRequestException badRequest() {
        return new BadRequestException("error.generic.bad.request", messageService.getMessage("error.generic.bad.request"));
    }

    static OffsetDateTime offset(LocalDateTime value) {
        return value == null ? null : value.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }
}
