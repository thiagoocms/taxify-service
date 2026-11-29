package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.CapturePeriodCount;
import br.com.cshub.taxify.domain.fiscaldocument.ProviderKey;
import br.com.cshub.taxify.domain.firmaccess.RecoveryTask;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.dto.capture.PeriodRequestDTO;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.FiscalDocumentType;
import br.com.cshub.taxify.enumerated.RecoveryTaskOrigin;
import br.com.cshub.taxify.enumerated.RecoveryTaskStatus;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CapturePeriodCountRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.repository.NsuComparisonRepository;
import br.com.cshub.taxify.repository.RecoveryTaskRepository;
import br.com.cshub.taxify.service.capture.period.PeriodRequestService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The read side of the NSU (spec section 6): the parallel comparison and its keys (NSU-RN-14), the period-queue list
 * (NSU-RN-28), the platform's aggregate (counts only) and the platform's choice of mode per firm. Firm users see their
 * firm (ADMIN) or their portfolio (FISCAL); a company outside it answers 404.
 */
@Service
public class NsuPanelService {

    static final int MAX_SIZE = 200;
    // N2-RN-04: NFSE only when asked for (the default stays NF-e and NFC-e)
    private static final Map<String, List<String>> TYPES = Map.of("NFE", List.of("NFE"), "NFCE", List.of("NFCE"),
            "NFSE", List.of("NFSE"));
    private static final Set<String> SIDES = Set.of(CaptureSide.RECEIVED.name(), CaptureSide.ISSUED.name());
    private static final Map<String, Comparator<NsuDTOs.ComparisonRow>> SORTS = Map.of(
            "onlyPeriod", Comparator.comparingLong(NsuDTOs.ComparisonRow::onlyPeriod),
            "onlyNsu", Comparator.comparingLong(NsuDTOs.ComparisonRow::onlyNsu),
            "nsuDelivered", Comparator.comparingLong(NsuDTOs.ComparisonRow::nsuDelivered),
            "providerCount", Comparator.comparing(NsuDTOs.ComparisonRow::providerCount, Comparator.nullsFirst(Comparator.naturalOrder())),
            "companyName", Comparator.comparing(NsuDTOs.ComparisonRow::companyName, Comparator.nullsFirst(String.CASE_INSENSITIVE_ORDER)));

    private final NsuComparisonRepository comparisonRepository;
    private final CapturePeriodCountRepository countRepository;
    private final CompanyRepository companyRepository;
    private final RecoveryTaskRepository taskRepository;
    private final CaptureStreamRepository streamRepository;
    private final CaptureStreamStatsRepository statsRepository;
    private final FirmCaptureProviderRepository providerRepository;
    private final NsuModeService modeService;
    private final TenantAccessService tenantAccess;
    private final MessageService messageService;
    private final Clock clock;
    private final AccountingFirmRepository firmRepository;
    private final NsuParallelReadinessService readinessService;
    private final NsuParallelExitService exitService;
    private final NsuHealthService healthService;
    private final NsuCredentialService credentialService;

    public NsuPanelService(NsuComparisonRepository comparisonRepository, CapturePeriodCountRepository countRepository,
                           CompanyRepository companyRepository, RecoveryTaskRepository taskRepository,
                           CaptureStreamRepository streamRepository, CaptureStreamStatsRepository statsRepository,
                           FirmCaptureProviderRepository providerRepository, NsuModeService modeService,
                           TenantAccessService tenantAccess, MessageService messageService, Clock clock,
                           AccountingFirmRepository firmRepository, NsuParallelReadinessService readinessService,
                           NsuParallelExitService exitService, NsuHealthService healthService,
                           NsuCredentialService credentialService) {
        this.healthService = healthService;
        this.credentialService = credentialService;
        this.firmRepository = firmRepository;
        this.readinessService = readinessService;
        this.exitService = exitService;
        this.comparisonRepository = comparisonRepository;
        this.countRepository = countRepository;
        this.companyRepository = companyRepository;
        this.taskRepository = taskRepository;
        this.streamRepository = streamRepository;
        this.statsRepository = statsRepository;
        this.providerRepository = providerRepository;
        this.modeService = modeService;
        this.tenantAccess = tenantAccess;
        this.messageService = messageService;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ comparison (NSU-RN-14)

    @Transactional(readOnly = true)
    public Page<NsuDTOs.ComparisonRow> comparison(String period, UUID companyId, String documentType, String side, int page,
                                                  int size, String sort) {
        YearMonth month = month(period);
        List<String> types = types(documentType);
        String sideFilter = side(side);
        checkPage(page, size);
        Comparator<NsuDTOs.ComparisonRow> order = order(sort);
        UUID firmId = currentFirm();
        Map<UUID, String> companies = scopeCompanies(firmId, companyId);
        NsuModeService.Mode mode = modeService.mode(firmId);
        Map<String, Integer> providerCounts = providerCounts(companies.keySet(), month);
        Map<String, NsuComparisonRepository.Row> rows = new HashMap<>();
        for (NsuComparisonRepository.Row row : comparisonRepository.compare(companies.keySet(), types, month.atDay(1).atStartOfDay(),
                month.plusMonths(1).atDay(1).atStartOfDay(), LocalDateTime.now(clock).minusHours(24))) {
            rows.put(row.companyId() + "|" + row.documentType() + "|" + row.side(), row);
        }
        List<NsuDTOs.ComparisonRow> result = new ArrayList<>();
        for (Map.Entry<UUID, String> company : companies.entrySet()) {
            for (String type : types) {
                for (String rowSide : sideFilter == null ? List.of(CaptureSide.RECEIVED.name(), CaptureSide.ISSUED.name())
                        : List.of(sideFilter)) {
                    NsuComparisonRepository.Row row = rows.get(company.getKey() + "|" + type + "|" + rowSide);
                    long onlyPeriod = row == null ? 0 : row.onlyPeriod();
                    long onlyNsu = row == null ? 0 : row.onlyNsu();
                    long delivered = row == null ? 0 : row.nsuDelivered();
                    Integer providerCount = "NFE".equals(type) ? providerCounts.get(company.getKey() + "|" + rowSide) : null;
                    String status = mode == NsuModeService.Mode.PERIOD ? "NOT_IN_PARALLEL"
                            : onlyPeriod > 0 ? "NSU_MISSING" : onlyNsu > 0 ? "NSU_EXTRA" : "MATCHING";
                    result.add(new NsuDTOs.ComparisonRow(company.getKey(), company.getValue(), type, rowSide, month.toString(),
                            onlyPeriod, onlyNsu, providerCount, delivered, status));
                }
            }
        }
        result.sort(order.thenComparing(row -> row.companyId().toString()).thenComparing(NsuDTOs.ComparisonRow::documentType)
                .thenComparing(NsuDTOs.ComparisonRow::side));
        // long: page * size of a large page number never overflows into a negative index
        int from = (int) Math.min(result.size(), (long) page * size);
        int to = (int) Math.min(result.size(), (long) from + size);
        return new PageImpl<>(result.subList(from, to), PageRequest.of(page, size), result.size());
    }

    @Transactional(readOnly = true)
    public Page<NsuDTOs.ComparisonKey> comparisonKeys(UUID companyId, String period, String documentType, String side, String kind,
                                                      int page, int size) {
        if (companyId == null) {
            throw invalid("companyId");
        }
        YearMonth month = month(period);
        List<String> types = types(documentType);
        String sideValue = side(side) == null ? CaptureSide.RECEIVED.name() : side(side);
        boolean onlyPeriod;
        if (kind == null || "ONLY_PERIOD".equals(kind)) {
            onlyPeriod = true;
        } else if ("ONLY_NSU".equals(kind)) {
            onlyPeriod = false;
        } else {
            throw invalid("kind");
        }
        checkPage(page, size);
        scopeCompanies(currentFirm(), companyId);
        LocalDateTime from = month.atDay(1).atStartOfDay();
        LocalDateTime to = month.plusMonths(1).atDay(1).atStartOfDay();
        LocalDateTime cut = LocalDateTime.now(clock).minusHours(24);
        long total = comparisonRepository.countKeys(companyId, types, sideValue, onlyPeriod, from, to, cut);
        List<NsuDTOs.ComparisonKey> keys = comparisonRepository.keys(companyId, types, sideValue, onlyPeriod, from, to, cut, size,
                (long) page * size).stream().map(key -> new NsuDTOs.ComparisonKey(key.documentId(), key.accessKey(), key.number(),
                key.issueDate(), key.firstSeenAt())).toList();
        return new PageImpl<>(keys, PageRequest.of(page, size), total);
    }

    /** The panel's summary of the parallel for one company in the current month (null = not in the parallel). */
    @Transactional(readOnly = true)
    public NsuDTOs.Parallel parallelOf(UUID firmId, UUID companyId) {
        if (modeService.mode(firmId) == NsuModeService.Mode.PERIOD) {
            return null;
        }
        YearMonth month = YearMonth.now(clock);
        long onlyPeriod = 0;
        long onlyNsu = 0;
        long delivered = 0;
        for (NsuComparisonRepository.Row row : comparisonRepository.compare(List.of(companyId), List.of("NFE", "NFCE"),
                month.atDay(1).atStartOfDay(), month.plusMonths(1).atDay(1).atStartOfDay(), LocalDateTime.now(clock).minusHours(24))) {
            onlyPeriod += row.onlyPeriod();
            onlyNsu += row.onlyNsu();
            delivered += row.nsuDelivered();
        }
        Integer providerCount = null;
        for (Integer count : providerCounts(Set.of(companyId), month).values()) {
            providerCount = count == null ? providerCount : (providerCount == null ? 0 : providerCount) + count;
        }
        return new NsuDTOs.Parallel(onlyPeriod, onlyNsu, providerCount, delivered);
    }

    // ------------------------------------------------------------------ period queue (NSU-RN-28)

    @Transactional(readOnly = true)
    public Page<PeriodRequestDTO> periodRequests(UUID companyId, String status, String origin, int page, int size) {
        checkPage(page, size);
        RecoveryTaskStatus statusFilter = null;
        boolean nothing = false;
        if (status != null) {
            switch (status) {
                case "PENDING" -> statusFilter = RecoveryTaskStatus.PENDING;
                case "DONE" -> statusFilter = RecoveryTaskStatus.DONE;
                case "FAILED" -> statusFilter = RecoveryTaskStatus.SKIPPED;
                case "RUNNING" -> nothing = true; // the queue keeps no running state
                default -> throw invalid("status");
            }
        }
        RecoveryTaskOrigin originFilter = null;
        if (origin != null) {
            try {
                originFilter = RecoveryTaskOrigin.valueOf(origin);
            } catch (IllegalArgumentException e) {
                throw invalid("origin");
            }
        }
        Map<UUID, String> companies = scopeCompanies(currentFirm(), companyId);
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdDate"), Sort.Order.desc("id")));
        if (nothing || companies.isEmpty()) {
            return new PageImpl<>(List.of(), pageable, 0);
        }
        // the names come from the companies already read for the scope: no query per row
        return taskRepository.findQueue(companies.keySet(), statusFilter, originFilter, pageable)
                .map(task -> toDto(task, companies.get(task.getCompanyId())));
    }

    private PeriodRequestDTO toDto(RecoveryTask task, String companyName) {
        return new PeriodRequestDTO(task.getId(), task.getCompanyId(), YearMonth.from(task.getPeriodStart()).toString(),
                PeriodRequestService.sideOf(task.getSource()), PeriodRequestService.documentTypeOf(task.getSource()),
                task.getOrigin().name(), PeriodRequestService.statusOf(task), task.getRequestedBy(), task.getCreatedDate(),
                task.getDoneAt(), null, task.getStatus() == RecoveryTaskStatus.SKIPPED ? "GAVE_UP" : null, companyName);
    }

    // ------------------------------------------------------------------ platform

    /** Counts of a day over every firm's NSU stream - no firm and no company in the answer. */
    @Transactional(readOnly = true)
    public NsuDTOs.PlatformSummary platformSummary(LocalDate date) {
        LocalDate day = date == null ? LocalDate.now(clock) : date;
        List<FirmCaptureProviderRepository.Row> firms = modeService.activeFirms();
        int onNsu = 0;
        int inParallel = 0;
        for (FirmCaptureProviderRepository.Row row : firms) {
            switch (modeService.modeOf(row)) {
                case NSU -> onNsu++;
                case PARALLEL -> inParallel++;
                default -> {
                }
            }
        }
        List<CaptureStreamRepository.Stream> streams = streamRepository.findFirmStreams(
                firms.stream().map(FirmCaptureProviderRepository.Row::firmId).toList(), ProviderKey.SIEG.value(), RetrievalMode.NSU.name());
        Map<String, Long> totals = statsRepository.totals(streams.stream().map(CaptureStreamRepository.Stream::id).toList(), day);
        int gaps = (int) streams.stream().filter(stream -> CaptureStreamCode.NSU_GAP.name().equals(stream.warningCode())).count();
        // N2-RN-40: how many firms need a look, and the read failures still open (counts only - no firm named)
        int critical = 0;
        int attention = 0;
        int firstLoad = 0;
        long readFailures = 0;
        for (NsuHealthService.FirmHealth item : healthService.evaluateAll().values()) {
            switch (item.health().level()) {
                case CRITICAL -> critical++;
                case ATTENTION -> attention++;
                case FIRST_LOAD, FIRST_LOAD_WAITING -> firstLoad++;
                default -> {
                }
            }
            readFailures += item.readFailuresOpen();
        }
        return new NsuDTOs.PlatformSummary(day, onNsu, inParallel, totals.get("requests"), totals.get("fetched"),
                totals.get("stored_new"), totals.get("unmatched"), totals.get("unsupported_cfe"), totals.get("skipped_nsu"),
                totals.get("discarded_too_old"), totals.get("parse_errors"), gaps, critical, attention, firstLoad, readFailures);
    }

    public NsuDTOs.CaptureProvider configure(UUID firmId, NsuDTOs.CaptureProviderRequest request, String actor) {
        if (request == null || request.mode() == null) {
            throw invalid("mode");
        }
        if (request.providerKey() != null && !ProviderKey.SIEG.value().equals(request.providerKey())) {
            throw invalid("providerKey");
        }
        RetrievalMode mode;
        if (RetrievalMode.NSU.name().equals(request.mode())) {
            mode = RetrievalMode.NSU;
        } else if (RetrievalMode.PERIOD.name().equals(request.mode())) {
            mode = RetrievalMode.PERIOD;
        } else {
            throw invalid("mode");
        }
        boolean withoutParallel = mode == RetrievalMode.NSU && Boolean.FALSE.equals(request.parallel());
        if (withoutParallel && request.parallelUntil() != null) {
            throw invalid("parallel"); // "no parallel" and a parallel end date contradict each other
        }
        if (request.parallelUntil() != null && request.parallelUntil().isBefore(LocalDate.now(clock).minusDays(1))) {
            throw invalid("parallelUntil");
        }
        checkFirmExists(firmId);
        // N2-RN-18 (a): never on without a usable SIEG key (409); a key the SIEG never confirmed goes on with a warning
        boolean alreadyOn = providerRepository.find(firmId, ProviderKey.SIEG.value())
                .filter(FirmCaptureProviderRepository.Row::enabled).isPresent();
        String credentialWarning = mode == RetrievalMode.NSU ? credentialService.requireUsable(firmId, alreadyOn) : null;
        FirmCaptureProviderRepository.Row row = withoutParallel ? modeService.configureNsuWithoutParallel(firmId, actor)
                : modeService.configure(firmId, mode, request.parallelUntil(), actor);
        return toDto(row).withCredentialWarning(credentialWarning);
    }

    /** The firm's choice (PERIOD with no row); 404 for a firm that does not exist, like the PUT. */
    public NsuDTOs.CaptureProvider providerOf(UUID firmId) {
        checkFirmExists(firmId);
        return providerRepository.find(firmId, ProviderKey.SIEG.value()).map(this::toDto)
                .orElseGet(() -> {
                    NsuDTOs.Credential credential = credentialService.credentialOf(firmId);
                    return new NsuDTOs.CaptureProvider(firmId, ProviderKey.SIEG.value(), RetrievalMode.PERIOD.name(), false, null,
                            null, NsuModeService.Mode.PERIOD.name(), modeService.globallyEnabled(), modeService.parallelDays(), null,
                            false, false, 0, readinessService.requiredDays(firmId), credential,
                            credentialService.preconditions(firmId, credential), null);
                });
    }

    /**
     * N2-RN-02: the platform ends the parallel ({@code CRITERIA_MET} or {@code OVERRIDE}); 404 for a firm that does not
     * exist. Approving again answers the current state (idempotent).
     */
    public NsuDTOs.CaptureProvider exitParallel(UUID firmId, NsuDTOs.ParallelExitRequest request, String actor) {
        NsuParallelExitService.Command command = exitService.parse(request);
        checkFirmExists(firmId);
        return toDto(exitService.exit(firmId, command, actor));
    }

    private void checkFirmExists(UUID firmId) {
        if (firmId == null || !firmRepository.existsById(firmId)) {
            throw new ResourceNotFoundException("error.generic.not.found", messageService.getMessage("error.generic.not.found"));
        }
    }

    private NsuDTOs.CaptureProvider toDto(FirmCaptureProviderRepository.Row row) {
        NsuDTOs.Credential credential = credentialService.credentialOf(row.firmId());
        NsuModeService.Mode mode = modeService.modeOf(row);
        NsuParallelReadinessService.Readiness readiness = mode == NsuModeService.Mode.PARALLEL
                ? readinessService.readinessOf(row.firmId(), row)
                : new NsuParallelReadinessService.Readiness(false, 0, readinessService.requiredDays(row.firmId()), false, List.of());
        return new NsuDTOs.CaptureProvider(row.firmId(), row.providerKey(), row.retrievalMode(), row.enabled(), row.validFrom(),
                row.parallelUntil(), mode.name(), modeService.globallyEnabled(), modeService.parallelDays(), exitOf(row),
                modeService.overdue(row), readiness.ready(), readiness.streakDays(), readiness.requiredDays(), credential,
                credentialService.preconditions(row.firmId(), credential), null);
    }

    private static NsuDTOs.ParallelExit exitOf(FirmCaptureProviderRepository.Row row) {
        return row.exitApproved() ? new NsuDTOs.ParallelExit(row.exitApprovedAt().atOffset(ZoneOffset.UTC), row.exitApprovedBy(),
                row.exitKind(), row.exitReason()) : null;
    }

    // ------------------------------------------------------------------ helpers

    private UUID currentFirm() {
        return tenantAccess.getCurrentAccountingFirmId().orElseThrow(() -> new ResourceNotFoundException("error.Company.not.found",
                messageService.getMessage("error.Company.not.found")));
    }

    /** The firm's active companies the user sees (name by id), or just {@code companyId} (404 outside). */
    private Map<UUID, String> scopeCompanies(UUID firmId, UUID companyId) {
        List<Company> firmCompanies = companyRepository.findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc(firmId);
        Map<UUID, String> names = firmCompanies.stream().filter(company -> companyId == null || company.getId().equals(companyId))
                .collect(Collectors.toMap(Company::getId, company -> company.getName() == null ? "" : company.getName(),
                        (a, b) -> a, LinkedHashMap::new));
        List<UUID> visible = tenantAccess.accessibleCompanyIds(names.keySet());
        if (companyId != null && !visible.contains(companyId)) {
            throw new ResourceNotFoundException("error.Company.not.found", messageService.getMessage("error.Company.not.found"));
        }
        Map<UUID, String> result = new LinkedHashMap<>();
        visible.forEach(id -> result.put(id, names.get(id)));
        return result;
    }

    private Map<String, Integer> providerCounts(Set<UUID> companyIds, YearMonth month) {
        Map<String, Integer> counts = new HashMap<>();
        if (companyIds.isEmpty()) {
            return counts;
        }
        for (CapturePeriodCount count : countRepository.findOfCompanies(companyIds, ProviderKey.SIEG, FiscalDocumentType.NFE)) {
            if (month.equals(count.getPeriodMonth()) && count.getProviderTotal() != null) {
                counts.put(count.getCompany().getId() + "|" + count.getSide().name(), count.getProviderTotal());
            }
        }
        return counts;
    }

    private YearMonth month(String period) {
        if (period == null || period.isBlank()) {
            throw invalid("period");
        }
        try {
            return YearMonth.parse(period.strip());
        } catch (DateTimeParseException e) {
            throw invalid("period");
        }
    }

    private List<String> types(String documentType) {
        if (documentType == null || documentType.isBlank()) {
            return List.of("NFE", "NFCE");
        }
        List<String> types = TYPES.get(documentType.strip().toUpperCase(Locale.ROOT));
        if (types == null) {
            throw invalid("documentType");
        }
        return types;
    }

    private String side(String side) {
        if (side == null || side.isBlank()) {
            return null;
        }
        String value = side.strip().toUpperCase(Locale.ROOT);
        if (!SIDES.contains(value)) {
            throw invalid("side");
        }
        return value;
    }

    private void checkPage(int page, int size) {
        if (page < 0) {
            throw invalid("page");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw invalid("size");
        }
    }

    private Comparator<NsuDTOs.ComparisonRow> order(String sort) {
        String value = sort == null || sort.isBlank() ? "onlyPeriod,desc" : sort.strip();
        String[] parts = value.split(",");
        Comparator<NsuDTOs.ComparisonRow> base = SORTS.get(parts[0].strip());
        if (base == null || parts.length > 2) {
            throw invalid("sort");
        }
        String direction = parts.length == 2 ? parts[1].strip().toLowerCase(Locale.ROOT) : "asc";
        if (!direction.equals("asc") && !direction.equals("desc")) {
            throw invalid("sort");
        }
        return direction.equals("desc") ? base.reversed() : base;
    }

    private BadRequestException invalid(String field) {
        return new BadRequestException("error.capture.filter.invalid", messageService.getMessage("error.capture.filter.invalid"),
                Map.of("invalidField", field));
    }
}
