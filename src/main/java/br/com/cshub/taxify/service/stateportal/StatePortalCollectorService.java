package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.stateportal.CollectionPlanner;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry;
import br.com.cshub.taxify.domain.stateportal.StatePortalImportTotals;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CollectorStatus;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CatchUp;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CollectionPlan;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CollectionRun;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CollectionRunPage;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.DaysRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.DaysResponse;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.FinishRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.Limits;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.MissingKeysRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.MissingKeysResponse;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.PlanItem;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.PlanRange;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.PlanTotals;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.QuotaRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.QuotaResponse;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.Schedule;
import br.com.cshub.taxify.enumerated.CollectionDayStatus;
import br.com.cshub.taxify.enumerated.CollectionGranularity;
import br.com.cshub.taxify.enumerated.CollectionPhase;
import br.com.cshub.taxify.enumerated.CollectionRunType;
import br.com.cshub.taxify.enumerated.CollectionScheduleMode;
import br.com.cshub.taxify.enumerated.CollectionStopReason;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.enumerated.StatePortalChannelStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.FirmAccessBlockedException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.repository.StatePortalCollectorRepository;
import br.com.cshub.taxify.repository.StatePortalCollectorRepository.RunRow;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccess;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The backend of the collector extension (spec 2026-12-04, phase 1b, routes 6.5 to 6.11): the plan of the round with the
 * cursor per company × model × day, the atomic daily quota in blocks, the keys still missing, the days covered and the
 * end of the run. The backend never touches the accountant's e-Fisco session: it only plans and receives.
 *
 * <p>Tony's adjustments of 2026-12-03: no ceiling per session by default (optional setting); the daily quota per firm
 * (default 3,000, override per firm) is the safety lock; the rounds may run at any hour.
 */
@Service
public class StatePortalCollectorService implements StatePortalRunLink {

    private static final Logger log = LoggerFactory.getLogger(StatePortalCollectorService.class);

    static final String PE = "PE";
    static final int MAX_KEYS = 25;
    static final int MAX_DAYS_PER_REPORT = 31;
    /** 6.5: a run is active while its heartbeat is this recent; the light routine abandons it after 10 min. */
    static final int ACTIVE_MINUTES = 5;
    static final int ABANDON_MINUTES = 10;

    private final StatePortalAccess access;
    private final StateOutboundProviderRegistry registry;
    private final StatePortalProperties properties;
    private final StatePortalScope scope;
    private final StatePortalCollectorRepository repository;
    private final StatePortalCompanyRepository companyRepository;
    private final CurrentUserService currentUserService;
    private final TenantAccessService tenantAccess;
    private final FirmAccessService firmAccessService;
    private final MessageService messageService;
    private final ObjectMapper json;
    private final Clock clock;

    public StatePortalCollectorService(StatePortalAccess access, StateOutboundProviderRegistry registry,
                                       StatePortalProperties properties, StatePortalScope scope,
                                       StatePortalCollectorRepository repository, StatePortalCompanyRepository companyRepository,
                                       CurrentUserService currentUserService, TenantAccessService tenantAccess,
                                       FirmAccessService firmAccessService, MessageService messageService, ObjectMapper json,
                                       Clock clock) {
        this.access = access;
        this.registry = registry;
        this.properties = properties;
        this.scope = scope;
        this.repository = repository;
        this.companyRepository = companyRepository;
        this.currentUserService = currentUserService;
        this.tenantAccess = tenantAccess;
        this.firmAccessService = firmAccessService;
        this.messageService = messageService;
        this.json = json;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 6.5

    public CollectionPlan plan(String uf, String runTypeValue, String extensionVersion) {
        User user = user();
        UUID firmId = user.getAccountingFirm().getId();
        access.requireCollector(firmId);
        requireUf(uf);
        requireWritable();
        CollectionRunType runType = parse(CollectionRunType.class, runTypeValue, CollectionRunType.MANUAL);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        repository.abandonStale(firmId, now.minusMinutes(ACTIVE_MINUTES), now);
        repository.activeRun(firmId).ifPresent(active -> {
            throw runActive(active);
        });
        int dailyLimit = properties.getCollector().dailyLimitOf(firmId);
        int used = repository.usedOn(firmId, today);
        int left = Math.max(0, dailyLimit - used);
        if (left <= 0) {
            throw dailyLimit(today, dailyLimit, used);
        }
        StatePortalScope.Snapshot snapshot = scope.load(firmId, tenantAccess.getRestrictedUserId().orElse(null), null);
        boolean requireLinked = properties.getCollector().isRequireLinkedList();
        if (requireLinked && snapshot.linkedReadAt() == null) {
            throw new ConflictException("error.stateportal.collector.linked.list.missing",
                    messageService.getMessage("error.stateportal.collector.linked.list.missing"));
        }
        Built built = build(firmId, snapshot, today, runType, requireLinked);
        boolean catchUp = built.items.stream().anyMatch(item -> !item.discovery() && item.pendingDays() > 0);
        CollectionPhase phase = catchUp ? CollectionPhase.INITIAL_LOAD : CollectionPhase.ROUTINE;
        CollectionScheduleMode mode = catchUp ? CollectionScheduleMode.CATCH_UP : CollectionScheduleMode.NORMAL;
        UUID runId = UUID.randomUUID();
        if (!repository.insertRun(runId, firmId, user.getId(), version(extensionVersion), phase.name(), mode.name(),
                runType.name(), planItems(built.items), now)) {
            throw runActive(repository.activeRun(firmId).orElse(null));
        }
        int pendingDays = built.items.stream().filter(item -> !item.discovery()).mapToInt(PlanItem::pendingDays).sum();
        log.info("stateportal.collector.plan run={} firm={} user={} runType={} mode={} items={} pendingDays={}"
                + " estimatedRequests={}", runId, firmId, user.getId(), runType, mode, built.items.size(), pendingDays,
                built.estimatedRequests);
        Integer perSession = properties.getCollector().getMaxRequestsPerSession() > 0
                ? properties.getCollector().getMaxRequestsPerSession() : null;
        return new CollectionPlan(runId, phase.name(),
                new Limits(properties.getCollector().getPauseMinMs(), properties.getCollector().getPauseMaxMs(),
                        perSession != null, perSession, dailyLimit, used, left, properties.getCollector().getQuotaBlock()),
                offset(snapshot.linkedReadAt()), built.items, new PlanTotals(pendingDays, built.estimatedRequests),
                schedule(mode, runType), new CatchUp(pendingDays, built.estimatedRequests,
                CollectionPlanner.estimatedFinish(today, built.estimatedRequests, left, dailyLimit)), built.skipped);
    }

    private record Built(List<PlanItem> items, int estimatedRequests, Map<String, Integer> skipped) {
    }

    /**
     * PES-RN-28 for the coverage screen and the panel: the last import, the 24 h banner and, while a day before today is
     * pending, the catch-up forecast - over the whole firm (the same items a MAIN plan would have). Null with the
     * collector off for the firm.
     */
    public CollectorStatus status(UUID firmId) {
        if (firmId == null || !access.collectorEnabledFor(firmId)) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        int staleHours = properties.getCollector().getStaleHours();
        Optional<LocalDateTime> last = repository.lastProductiveRunAt(firmId);
        Long hours = last.map(at -> Math.max(0, ChronoUnit.HOURS.between(at, now))).orElse(null);
        StatePortalScope.Snapshot snapshot = scope.load(firmId, null, null);
        boolean requireLinked = properties.getCollector().isRequireLinkedList();
        Built built = build(firmId, snapshot, today, CollectionRunType.MAIN, requireLinked && snapshot.linkedReadAt() != null);
        int pendingDays = built.items.stream().filter(item -> !item.discovery()).mapToInt(PlanItem::pendingDays).sum();
        if (pendingDays == 0) {
            return new CollectorStatus(offset(last.orElse(null)), hours, hours != null && hours > staleHours, staleHours,
                    CollectionScheduleMode.NORMAL.name(), null);
        }
        int dailyLimit = properties.getCollector().dailyLimitOf(firmId);
        int left = Math.max(0, dailyLimit - repository.usedOn(firmId, today));
        return new CollectorStatus(offset(last.orElse(null)), hours, hours == null || hours > staleHours, staleHours,
                CollectionScheduleMode.CATCH_UP.name(), new CatchUp(pendingDays, built.estimatedRequests,
                CollectionPlanner.estimatedFinish(today, built.estimatedRequests, left, dailyLimit)));
    }

    /** PES-RN-21: linked, active, in the plan, of PE (and in the portfolio, already by the snapshot), by model. */
    private Built build(UUID firmId, StatePortalScope.Snapshot snapshot, LocalDate today, CollectionRunType runType,
                        boolean requireLinked) {
        LocalDate since = today.minusDays(properties.getCollector().getInitialLoadDays());
        Map<String, Map<LocalDate, CollectionPlanner.DayRow>> rows = new HashMap<>();
        for (StatePortalCollectorRepository.DayRow row : repository.days(firmId, since.minusDays(370))) {
            rows.computeIfAbsent(StatePortalCompanyRepository.key(row.companyId(), row.model()), k -> new HashMap<>())
                    .put(row.day(), new CollectionPlanner.DayRow(row.status(), row.granularity()));
        }
        Map<String, Integer> skipped = new LinkedHashMap<>();
        skipped.put("NOT_LINKED", 0);
        skipped.put("NO_STATE_REGISTRATION", 0);
        skipped.put("NOT_IN_PORTFOLIO", 0);
        skipped.put("NO_RECENT_EMISSION", 0);
        record Candidate(PlanItem item, int rank, String name) {
        }
        List<Candidate> nfe = new ArrayList<>();
        List<Candidate> nfce = new ArrayList<>();
        int estimated = 0;
        for (StatePortalScope.CompanyView company : snapshot.companies()) {
            if (!company.applies() || !PE.equals(company.provider().uf()) || !company.row().active() || !company.inPlan()) {
                continue;
            }
            if (requireLinked && !Boolean.TRUE.equals(company.linked())) {
                skipped.merge("NOT_LINKED", 1, Integer::sum);
                continue;
            }
            for (StatePortalScope.ModelView model : company.models()) {
                Map<LocalDate, CollectionPlanner.DayRow> companyRows =
                        rows.getOrDefault(StatePortalCompanyRepository.key(company.row().companyId(), model.model()), Map.of());
                if ("65".equals(model.model()) && company.stateRegistration() == null) {
                    skipped.merge("NO_STATE_REGISTRATION", 1, Integer::sum);
                    continue;
                }
                // PES-RN-21: a model without any history (no outgoing note in 90 days, no import) is still searched, so
                // the notes that exist only in the e-Fisco are found - weekly and at the end of the queue (discovery)
                boolean discovery = model.outbound() == null && model.coverage() == null;
                CollectionPlanner.Plan plan = discovery
                        ? CollectionPlanner.discovery(companyRows, today, properties.getCollector().getInitialLoadDays(), runType)
                        : CollectionPlanner.plan(companyRows, today, properties.getCollector().getInitialLoadDays(),
                        properties.getCollector().getRereadDays(), runType);
                if (plan.empty()) {
                    if (discovery) {
                        skipped.merge("NO_RECENT_EMISSION", 1, Integer::sum);
                    }
                    continue;
                }
                if (!discovery) {
                    estimated += CollectionPlanner.estimateRequests(plan.pendingRanges(),
                            model.outbound() == null ? 0 : model.outbound().recentNotes());
                }
                PlanItem item = new PlanItem(company.row().companyId(), company.row().name(), company.row().cnpj(),
                        company.stateRegistration(), model.model(), plan.preferred().name(),
                        plan.ranges().stream().map(r -> new PlanRange(r.from(), r.to())).toList(), plan.pendingDays(),
                        model.status().name(), discovery);
                int rank = discovery ? 3 : model.status() == StatePortalChannelStatus.NEVER_IMPORTED ? 0
                        : model.status() == StatePortalChannelStatus.STALE ? 1 : 2;
                ("65".equals(model.model()) ? nfce : nfe).add(new Candidate(item, rank, company.row().name()));
            }
        }
        Comparator<Candidate> order = Comparator.comparingInt(Candidate::rank)
                .thenComparing(c -> -c.item().pendingDays())
                .thenComparing(c -> c.name() == null ? "" : c.name().toLowerCase(Locale.ROOT));
        nfe.sort(order);
        nfce.sort(order);
        List<PlanItem> items = new ArrayList<>(nfe.size() + nfce.size());
        // the models with history first (NF-e and NFC-e interleaved), the discovery ones (rank 3) only at the end
        interleave(items, nfe.stream().filter(c -> c.rank() < 3).map(Candidate::item).toList(),
                nfce.stream().filter(c -> c.rank() < 3).map(Candidate::item).toList());
        interleave(items, nfe.stream().filter(c -> c.rank() == 3).map(Candidate::item).toList(),
                nfce.stream().filter(c -> c.rank() == 3).map(Candidate::item).toList());
        return new Built(items, estimated, skipped);
    }

    private static void interleave(List<PlanItem> target, List<PlanItem> nfe, List<PlanItem> nfce) {
        for (int i = 0; i < Math.max(nfe.size(), nfce.size()); i++) {
            if (i < nfe.size()) {
                target.add(nfe.get(i));
            }
            if (i < nfce.size()) {
                target.add(nfce.get(i));
            }
        }
    }

    private Schedule schedule(CollectionScheduleMode mode, CollectionRunType runType) {
        StatePortalProperties.Collector c = properties.getCollector();
        return new Schedule(StatePortalProperties.Collector.time(c.getMainRunAt(), "08:00"), c.getIntradayEveryMinutes(),
                c.isIntradayWindowEnabled(), StatePortalProperties.Collector.time(c.getIntradayFrom(), "00:00"),
                StatePortalProperties.Collector.time(c.getIntradayTo(), "23:59"), c.getCatchupEveryMinutes(), mode.name(),
                ClockConfig.RECIFE.getId(), runType.name());
    }

    // ------------------------------------------------------------------ 6.6

    public QuotaResponse quota(UUID runId, QuotaRequest request) {
        UUID firmId = firm();
        access.requireCollector(firmId);
        RunRow run = activeRunOf(firmId, runId);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        int block = properties.getCollector().getQuotaBlock();
        int requested = request == null || request.requested() == null ? block : Math.max(0, Math.min(block, request.requested()));
        int usedSinceLast = request == null || request.usedSinceLast() == null ? 0 : Math.max(0, request.usedSinceLast());
        int dailyLimit = properties.getCollector().dailyLimitOf(firmId);
        int perSession = properties.getCollector().getMaxRequestsPerSession();
        if (requested == 0) {
            // heartbeat only (the extension waits for the Fiscal's captcha or login, ~every 2 min): no quota is taken
            repository.addQuota(runId, 0, usedSinceLast, now);
            int usedToday = repository.usedOn(firmId, today);
            return new QuotaResponse(0, Math.max(0, dailyLimit - usedToday),
                    perSession > 0 ? Math.max(0, perSession - run.granted()) : null, usedToday, dailyLimit,
                    run.requests() + usedSinceLast);
        }
        Integer leftSession = perSession > 0 ? Math.max(0, perSession - run.granted()) : null;
        if (leftSession != null && leftSession == 0) {
            repository.addQuota(runId, 0, usedSinceLast, now);
            throw new ConflictException("error.stateportal.collector.session.limit",
                    messageService.getMessage("error.stateportal.collector.session.limit"), Map.of("limit", perSession));
        }
        int wanted = leftSession == null ? requested : Math.min(requested, leftSession);
        int granted = repository.reserve(firmId, today, wanted, dailyLimit);
        repository.addQuota(runId, granted, usedSinceLast, now);
        int usedToday = repository.usedOn(firmId, today);
        if (granted == 0 && wanted > 0) {
            throw dailyLimit(today, dailyLimit, usedToday);
        }
        return new QuotaResponse(granted, Math.max(0, dailyLimit - usedToday),
                leftSession == null ? null : leftSession - granted, usedToday, dailyLimit, run.requests() + usedSinceLast);
    }

    // ------------------------------------------------------------------ 6.10

    public MissingKeysResponse missingKeys(UUID runId, MissingKeysRequest request) {
        UUID firmId = firm();
        access.requireCollector(firmId);
        RunRow run = activeRunOf(firmId, runId);
        if (request == null || request.companyId() == null || request.model() == null) {
            throw badRequest();
        }
        requireInPlan(run, request.companyId(), request.model());
        requireInPortfolio(firmId, request.companyId());
        List<String> keys = request.keys() == null ? List.of() : request.keys();
        if (keys.size() > MAX_KEYS || keys.stream().anyMatch(key -> key == null || !key.matches("\\d{44}"))) {
            throw badRequest();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        repository.heartbeat(runId, now);
        Set<String> unique = new LinkedHashSet<>(keys);
        Map<String, UUID> existing = companyRepository.existingKeys(request.companyId(), unique);
        existing.values().forEach(documentId -> companyRepository.recordSeen(documentId, request.companyId(),
                "STATE_PORTAL_PE", RetrievalMode.NONE.name(), now));
        List<String> missing = unique.stream().filter(key -> !existing.containsKey(key)).toList();
        return new MissingKeysResponse(missing, existing.size());
    }

    // ------------------------------------------------------------------ 6.11

    public DaysResponse days(UUID runId, DaysRequest request) {
        UUID firmId = firm();
        access.requireCollector(firmId);
        RunRow run = activeRunOf(firmId, runId);
        if (request == null || request.companyId() == null || request.model() == null || request.from() == null
                || request.to() == null || request.to().isBefore(request.from())
                || ChronoUnit.DAYS.between(request.from(), request.to()) >= MAX_DAYS_PER_REPORT) {
            throw badRequest();
        }
        requireInPlan(run, request.companyId(), request.model());
        requireInPortfolio(firmId, request.companyId());
        CollectionDayStatus status = parse(CollectionDayStatus.class, request.status(), null);
        if (status == null || status == CollectionDayStatus.PENDING) {
            throw badRequest();
        }
        CollectionGranularity granularity = parse(CollectionGranularity.class, request.granularity(), null);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        if (request.to().isAfter(today)) {
            throw badRequest();
        }
        if (status == CollectionDayStatus.DONE && run.importFailures() > 0) {
            throw new ConflictException("error.stateportal.collector.days.import.failed",
                    messageService.getMessage("error.stateportal.collector.days.import.failed"));
        }
        List<LocalDate> closed = new ArrayList<>();
        List<LocalDate> stillOpen = new ArrayList<>();
        for (LocalDate day = request.from(); !day.isAfter(request.to()); day = day.plusDays(1)) {
            // PES-RN-21: today never becomes DONE on its own day
            (day.equals(today) ? stillOpen : closed).add(day);
        }
        if (!closed.isEmpty()) {
            repository.upsertDays(firmId, request.companyId(), request.model(), closed, status, granularity,
                    request.listed(), runId, now);
        }
        if (!stillOpen.isEmpty()) {
            repository.upsertDays(firmId, request.companyId(), request.model(), stillOpen, CollectionDayStatus.PENDING,
                    granularity, request.listed(), runId, now);
        }
        if (status == CollectionDayStatus.DONE) {
            repository.addDaysDone(runId, closed.size());
        }
        repository.heartbeat(runId, now);
        log.info("stateportal.collector.query run={} company={} model={} days={} status={}", runId, request.companyId(),
                request.model(), closed.size() + stillOpen.size(), status);
        return new DaysResponse(closed.size(), status.name());
    }

    // ------------------------------------------------------------------ 6.7

    public CollectionRun finish(UUID runId, FinishRequest request) {
        UUID firmId = firm();
        access.requireCollector(firmId);
        RunRow run = ownRun(firmId, runId);
        if (!"STARTED".equals(run.status())) {
            return toDto(run);
        }
        CollectionStopReason reason = parse(CollectionStopReason.class, request == null ? null : request.stopReason(), null);
        if (reason == null) {
            throw badRequest();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        StatePortalCollectorRepository.FinishCounts counts = new StatePortalCollectorRepository.FinishCounts(reason.name(),
                request.httpStatus(), nn(request.captchas()), nn(request.requests()), nn(request.queries()),
                nn(request.pages()), nn(request.downloads()), nn(request.skippedTooMany()), version(request.extensionVersion()));
        if (repository.finish(runId, counts, now)) {
            int unused = Math.min(nn(request.unusedQuota()), Math.max(0, run.granted() - Math.max(run.requests(), counts.requests())));
            // back to the day the quota was granted (a run across midnight never inflates the new day), at most what it got
            StatePortalCollectorRepository.QuotaDay quotaDay = repository.quotaDay(runId);
            if (quotaDay.day() != null) {
                repository.giveBack(firmId, quotaDay.day(), Math.min(unused, quotaDay.granted()));
            }
        }
        RunRow finished = repository.findRun(firmId, runId).orElseThrow(this::runNotFound);
        log.info("stateportal.collector.run run={} firm={} user={} version={} mode={} status={} stopReason={} httpStatus={}"
                        + " queries={} pages={} downloads={} ms={}", runId, firmId, finished.userId(),
                finished.extensionVersion(), finished.mode(), finished.status(), finished.stopReason(), finished.httpStatus(),
                finished.queries(), finished.pages(), finished.downloads(),
                finished.startedAt() == null ? null : ChronoUnit.MILLIS.between(finished.startedAt(), now));
        return toDto(finished);
    }

    public CollectionRunPage runs(Integer page, Integer size) {
        UUID firmId = firm();
        access.requireCollector(firmId);
        int p = page == null ? 0 : page;
        int s = size == null ? 20 : size;
        if (p < 0 || s < 1 || s > 100) {
            throw badRequest();
        }
        UUID userId = tenantAccess.getRestrictedUserId().orElse(null);
        return new CollectionRunPage(repository.runs(firmId, userId, p, s).stream().map(this::toDto).toList(), p, s,
                repository.countRuns(firmId, userId));
    }

    /** The light routine: runs without heartbeat for 10 min become ABANDONED. */
    public int abandonStale() {
        LocalDateTime now = LocalDateTime.now(clock);
        return repository.abandonStale(null, now.minusMinutes(ABANDON_MINUTES), now);
    }

    // ------------------------------------------------------------------ 6.9 (StatePortalRunLink)

    @Override
    public void requireActive(UUID firmId, UUID runId) {
        access.requireCollector(firmId);
        activeRunOf(firmId, runId);
        repository.heartbeat(runId, LocalDateTime.now(clock));
    }

    @Override
    public void recordImport(UUID firmId, UUID runId, StatePortalImportTotals totals, boolean accepted) {
        try {
            repository.updateImport(runId, current -> {
                StatePortalImportTotals sum = parseTotals(current).plus(totals);
                try {
                    return json.writeValueAsString(sum);
                } catch (RuntimeException e) {
                    return current;
                }
            }, accepted);
        } catch (RuntimeException e) {
            // auxiliary write: never fails the import
            log.warn("stateportal.collector.import.record.failed run={} error={}", runId, e.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The run of the firm AND of the calling user (the collector token is issued to the same user): another user's run
     * answers 404, as another firm's.
     */
    private RunRow ownRun(UUID firmId, UUID runId) {
        RunRow run = repository.findRun(firmId, runId).orElseThrow(this::runNotFound);
        UUID userId = currentUserService.getCurrentUser().map(User::getId).orElse(null);
        if (userId == null || !userId.equals(run.userId())) {
            throw runNotFound();
        }
        return run;
    }

    /** 6.10/6.11: the FISCAL only reaches the companies of his portfolio today (the ADMIN, the whole firm). */
    private void requireInPortfolio(UUID firmId, UUID companyId) {
        UUID restricted = tenantAccess.getRestrictedUserId().orElse(null);
        if (restricted == null) {
            return;
        }
        boolean inPortfolio = companyRepository.companies(firmId, restricted).stream()
                .anyMatch(row -> row.companyId().equals(companyId) && row.inPortfolio());
        if (!inPortfolio) {
            throw new ResourceNotFoundException("error.Company.not.found", messageService.getMessage("error.Company.not.found"));
        }
    }

    private RunRow activeRunOf(UUID firmId, UUID runId) {
        RunRow run = ownRun(firmId, runId);
        if (!"STARTED".equals(run.status())) {
            throw new ConflictException("error.stateportal.collector.run.finished",
                    messageService.getMessage("error.stateportal.collector.run.finished"));
        }
        return run;
    }

    /** 6.10/6.11: a company and model out of the run's plan answers 404 (as a company of another firm). */
    private void requireInPlan(RunRow run, UUID companyId, String model) {
        Set<String> planned = new HashSet<>(Arrays.asList(run.planItems() == null ? new String[0] : run.planItems().split(",")));
        if (!planned.contains(StatePortalCompanyRepository.key(companyId, model))) {
            throw new ResourceNotFoundException("error.Company.not.found", messageService.getMessage("error.Company.not.found"));
        }
    }

    private static String planItems(List<PlanItem> items) {
        return String.join(",", items.stream().map(i -> StatePortalCompanyRepository.key(i.companyId(), i.model())).toList());
    }

    private void requireUf(String uf) {
        if (registry.byUf(uf).isEmpty()) {
            throw new ResourceNotFoundException("error.stateportal.provider.not.found",
                    messageService.getMessage("error.stateportal.provider.not.found"));
        }
        if (!registry.enabled(uf)) {
            throw new ConflictException("error.stateportal.provider.disabled",
                    messageService.getMessage("error.stateportal.provider.disabled"));
        }
        if (!PE.equals(StateOutboundProviderRegistry.normalize(uf))) {
            throw new ResourceNotFoundException("error.stateportal.provider.not.found",
                    messageService.getMessage("error.stateportal.provider.not.found"));
        }
    }

    /** The plan is a GET that starts a run: a read-only firm never collects (F1-RN-10). */
    private void requireWritable() {
        Optional<FirmAccess> access = firmAccessService.currentAccess();
        if (access.isPresent() && access.get().readOnly()) {
            throw new FirmAccessBlockedException(messageService.getMessage("error.firm.access.blocked"), access.get());
        }
    }

    private ConflictException runActive(RunRow active) {
        Map<String, Object> extras = new HashMap<>();
        extras.put("startedBy", active == null ? null : active.userName());
        return new ConflictException("error.stateportal.collector.run.active",
                messageService.getMessage("error.stateportal.collector.run.active"), extras);
    }

    /** 429 with {@code retryAt} at the next 00:00 of Recife (CT-PES-15a, 16). */
    private TooManyRequestsException dailyLimit(LocalDate today, int limit, int used) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("retryAt", today.plusDays(1).atStartOfDay(ClockConfig.RECIFE).toOffsetDateTime());
        extras.put("limit", limit);
        extras.put("used", used);
        return new TooManyRequestsException("error.stateportal.collector.daily.limit",
                messageService.getMessage("error.stateportal.collector.daily.limit"), extras);
    }

    private ResourceNotFoundException runNotFound() {
        return new ResourceNotFoundException("error.stateportal.collector.run.not.found",
                messageService.getMessage("error.stateportal.collector.run.not.found"));
    }

    private BadRequestException badRequest() {
        return new BadRequestException("error.generic.bad.request", messageService.getMessage("error.generic.bad.request"));
    }

    private User user() {
        return currentUserService.getCurrentUser().orElseThrow();
    }

    private UUID firm() {
        return user().getAccountingFirm().getId();
    }

    CollectionRun toDto(RunRow run) {
        return new CollectionRun(run.id(), run.status(), run.phase(), run.mode(), run.runType(), run.stopReason(),
                run.httpStatus(), run.userName(), offset(run.startedAt()), offset(run.heartbeatAt()), offset(run.finishedAt()),
                run.requests(), run.granted(), run.captchas(), run.queries(), run.pages(), run.downloads(),
                run.skippedTooMany(), run.daysDone(), run.zipsAccepted(), run.importFailures(), parseTotals(run.importTotals()));
    }

    private StatePortalImportTotals parseTotals(String value) {
        if (value == null || value.isBlank()) {
            return StatePortalImportTotals.ZERO;
        }
        try {
            return json.readValue(value, StatePortalImportTotals.class);
        } catch (RuntimeException e) {
            return StatePortalImportTotals.ZERO;
        }
    }

    static OffsetDateTime offset(LocalDateTime value) {
        return value == null ? null : value.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private static String version(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String clean = value.strip().replaceAll("[^0-9A-Za-z._-]", "");
        return clean.length() > 20 ? clean.substring(0, 20) : clean;
    }

    private static int nn(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }

    private <E extends Enum<E>> E parse(Class<E> type, String value, E fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw badRequest();
        }
    }
}
