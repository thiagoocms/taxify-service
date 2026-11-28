package br.com.cshub.taxify.service.capture.period;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.validation.CompanyValidation;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.NamedLocks;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.firmaccess.RecoveryTask;
import br.com.cshub.taxify.domain.fiscaldocument.ProviderKey;
import br.com.cshub.taxify.dto.capture.PeriodRequestQueuedDTO;
import br.com.cshub.taxify.dto.capture.PeriodRequestTaskDTO;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.enumerated.RecoveryTaskOrigin;
import br.com.cshub.taxify.enumerated.RecoveryTaskSource;
import br.com.cshub.taxify.enumerated.RecoveryTaskStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.repository.CapturePriorityRequestRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.RecoveryTaskRepository;
import br.com.cshub.taxify.service.capture.CaptureEntitlement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.HashSet;

/**
 * The period-mode queue (NSU-RN-26, 28): manual periods ("puxar outubro da E1"), the first load of a company created
 * with the NSU on and the recovery of an NSU gap become tasks in {@code recovery_tasks}, served by the period scheduler
 * one page per company turn - never a provider call inside the request. One task = company x month x source (the source
 * carries the side and the type). The unique key (scope, source, month) keeps one task per month: asking again returns
 * the open one, and a finished one is opened again. The firm's open manual tasks are limited
 * ({@code TAXIFY_CAPTURE_PERIOD_MAX_OPEN_PER_FIRM}) under a named lock of the firm; the system's tasks are not.
 */
@Service
public class PeriodRequestService {

    private static final Logger log = LoggerFactory.getLogger(PeriodRequestService.class);
    /** The period mode serves about one page per company turn; SIEG baixar-xmls is 2/min per API key. */
    static final int SECONDS_PER_TASK = 30;
    private static final String LOCK_PREFIX = "taxify-period-";

    public enum DocumentType { NFE, NFSE }

    private final RecoveryTaskRepository taskRepository;
    private final CompanyRepository companyRepository;
    private final CapturePriorityRequestRepository lockRepository;
    private final CaptureEntitlement entitlement;
    private final PeriodQueueProperties properties;
    private final MessageService messageService;
    private final Clock clock;
    private final TransactionTemplate ownTransaction;
    private final TransactionTemplate transaction;
    private CompanyValidation companyValidation;
    private CurrentUserService currentUserService;

    @Autowired
    void setRequestContext(CompanyValidation companyValidation, CurrentUserService currentUserService) {
        this.companyValidation = companyValidation;
        this.currentUserService = currentUserService;
    }

    public PeriodRequestService(RecoveryTaskRepository taskRepository, CompanyRepository companyRepository,
                                CapturePriorityRequestRepository lockRepository, CaptureEntitlement entitlement,
                                PeriodQueueProperties properties, MessageService messageService, Clock clock,
                                PlatformTransactionManager transactionManager) {
        this.taskRepository = taskRepository;
        this.companyRepository = companyRepository;
        this.lockRepository = lockRepository;
        this.entitlement = entitlement;
        this.properties = properties;
        this.messageService = messageService;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ system tasks

    /** NSU-RN-09: the months of the reach for every SIEG company of the firm, both sides. @return tasks new or reopened */
    public int enqueueNsuGap(UUID firmId, List<YearMonth> months) {
        int added = 0;
        for (UUID companyId : siegCompanies(firmId)) {
            added += enqueueSystem(firmId, companyId, months, RecoveryTaskOrigin.NSU_GAP);
        }
        return added;
    }

    /** NSU-RN-13: a company created with the NSU on gets the months of the reach before its creation by the period mode. */
    public int enqueueNewCompany(UUID firmId, UUID companyId, List<YearMonth> months) {
        return enqueueSystem(firmId, companyId, months, RecoveryTaskOrigin.NEW_COMPANY);
    }

    /**
     * NSU-RN-13 for every way a company is created (screen, Acessórias import, signup): the companies among
     * {@code createdOnOrAfter} that have no first-load task yet get it now - the months of the reach up to the month of
     * their creation. One query for the firm's existing first loads.
     *
     * @param created the firm's SIEG companies with the day they were created
     * @return tasks created
     */
    public int enqueueNewCompanies(UUID firmId, Map<UUID, LocalDate> created, LocalDate nsuOnSince, List<YearMonth> reachMonths) {
        if (nsuOnSince == null || created.isEmpty()) {
            return 0;
        }
        Set<UUID> done = new HashSet<>(taskRepository.findCompanyIdsWithOrigin(firmId, RecoveryTaskOrigin.NEW_COMPANY));
        int added = 0;
        for (Map.Entry<UUID, LocalDate> company : created.entrySet()) {
            LocalDate createdOn = company.getValue();
            if (createdOn == null || createdOn.isBefore(nsuOnSince) || done.contains(company.getKey())) {
                continue;
            }
            YearMonth createdMonth = YearMonth.from(createdOn);
            List<YearMonth> months = reachMonths.stream().filter(month -> !month.isAfter(createdMonth)).toList();
            added += enqueueNewCompany(firmId, company.getKey(), months);
        }
        return added;
    }

    private int enqueueSystem(UUID firmId, UUID companyId, List<YearMonth> months, RecoveryTaskOrigin origin) {
        int added = 0;
        for (YearMonth month : months) {
            for (RecoveryTaskSource source : sourcesOf(DocumentType.NFE, null)) {
                if (upsert(firmId, companyId, source, month, origin, null).changed()) {
                    added++;
                }
            }
        }
        return added;
    }

    // ------------------------------------------------------------------ manual period

    /** TAXIFY_CAPTURE_PERIOD_QUEUE_ENABLED: the "Sincronizar" routes queue (202) instead of calling the SIEG in the request. */
    public boolean queueEnabled() {
        return properties.isQueueManualRequests();
    }

    /**
     * A manual period of the current user: the company checked as everywhere ({@code CompanyValidation}: other firm or
     * outside the portfolio = 404; a blocked firm already stopped at the read-only filter, 403).
     */
    public PeriodRequestQueuedDTO requestManual(String companyId, LocalDate from, LocalDate to, CaptureSide side, DocumentType type) {
        UUID id;
        try {
            id = UUID.fromString(companyId == null ? "" : companyId.strip());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("error.generic.bad.request", messageService.getMessage("error.generic.bad.request"));
        }
        Company company = companyValidation.checkExist(id);
        String login = currentUserService.getCurrentUser().map(user -> user.getLogin()).orElse(null);
        return requestManual(company, from, to, side, type, login == null || login.length() <= 50 ? login : login.substring(0, 50));
    }

    /**
     * NSU-RN-28: the issue dates of the request turned into whole months (at most {@code maxMonthsPerRequest}), one task
     * per month and side (NF-e) or per month (NFS-e). Called with the company already checked (carteira, plan, blocked
     * firm) by the caller.
     *
     * @param side null = both sides (NF-e only)
     */
    public PeriodRequestQueuedDTO requestManual(Company company, LocalDate from, LocalDate to, CaptureSide side,
                                                DocumentType type, String login) {
        List<YearMonth> months = months(from, to);
        UUID firmId = company.getAccountingFirm().getId();
        List<RecoveryTaskSource> sources = sourcesOf(type, side);
        List<Upsert> results = transaction.execute(status -> {
            NamedLocks.Held lock = NamedLocks.untilTransactionEnds(
                    () -> lockRepository.getLock(NamedLocks.name(LOCK_PREFIX, firmId.toString()), 5),
                    () -> lockRepository.releaseLock(NamedLocks.name(LOCK_PREFIX, firmId.toString())));
            try {
                return requestUnderLock(firmId, company.getId(), months, sources, login);
            } finally {
                if (lock != null) {
                    lock.close();
                }
            }
        });
        List<PeriodRequestTaskDTO> tasks = new ArrayList<>();
        RecoveryTask first = null;
        for (Upsert result : results) {
            RecoveryTask task = result.task();
            first = first == null ? task : first;
            tasks.add(new PeriodRequestTaskDTO(YearMonth.from(task.getPeriodStart()).toString(), sideOf(task.getSource()),
                    documentTypeOf(task.getSource()), statusOf(task)));
        }
        long position = first == null || first.getCreatedDate() == null ? 0
                : taskRepository.countOpenQueueAhead(firmId, RecoveryTaskStatus.PENDING, first.getCreatedDate());
        LocalDateTime estimatedAt = LocalDateTime.now(clock).plusSeconds((position + tasks.size()) * SECONDS_PER_TASK);
        log.info("capture.period.requested firm={} company={} tasks={} position={}", firmId, company.getId(), tasks.size(), position);
        return new PeriodRequestQueuedDTO(first == null ? null : first.getId(), tasks, position, estimatedAt);
    }

    private List<Upsert> requestUnderLock(UUID firmId, UUID companyId, List<YearMonth> months, List<RecoveryTaskSource> sources,
                                          String login) {
        int wanted = 0;
        for (YearMonth month : months) {
            for (RecoveryTaskSource source : sources) {
                Optional<RecoveryTask> existing = taskRepository.findByScopeIdAndSourceAndPeriodStart(companyId, source, month.atDay(1));
                if (existing.isEmpty() || !existing.get().isPending()) {
                    wanted++;
                }
            }
        }
        long inUse = taskRepository.countByAccountingFirmIdAndOriginAndStatusAndDeletedIsFalse(firmId,
                RecoveryTaskOrigin.MANUAL_PERIOD, RecoveryTaskStatus.PENDING);
        int limit = properties.getMaxOpenPerFirm();
        if (wanted > 0 && inUse + wanted > limit) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("limit", limit);
            extras.put("inUse", inUse);
            throw new ConflictException("error.capture.period.limit", messageService.getMessage("error.capture.period.limit"), extras);
        }
        List<Upsert> results = new ArrayList<>();
        for (YearMonth month : months) {
            for (RecoveryTaskSource source : sources) {
                results.add(upsertHere(firmId, companyId, source, month, RecoveryTaskOrigin.MANUAL_PERIOD, login));
            }
        }
        return results;
    }

    /** Whole months from the dates, at most the limit (CT-NSU-26: 12 months = 24 tasks; 13 = 400 with maxMonths). */
    public List<YearMonth> months(LocalDate from, LocalDate to) {
        int max = properties.getMaxMonthsPerRequest();
        if (from == null || to == null || to.isBefore(from)) {
            throw rangeInvalid(max);
        }
        YearMonth first = YearMonth.from(from);
        YearMonth last = YearMonth.from(to);
        YearMonth current = YearMonth.now(clock);
        if (last.isAfter(current)) {
            last = current;
        }
        List<YearMonth> months = new ArrayList<>();
        for (YearMonth month = first; !month.isAfter(last); month = month.plusMonths(1)) {
            months.add(month);
            if (months.size() > max) {
                throw rangeInvalid(max);
            }
        }
        if (months.isEmpty()) {
            throw rangeInvalid(max);
        }
        return months;
    }

    private BadRequestException rangeInvalid(int max) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("maxMonths", max);
        return new BadRequestException("error.capture.period.range.invalid",
                messageService.getMessage("error.capture.period.range.invalid", String.valueOf(max)), extras);
    }

    // ------------------------------------------------------------------ the upsert

    /** {@code changed}: created or reopened (an open task asked again changes nothing). */
    record Upsert(RecoveryTask task, boolean changed) {
    }

    /** In a transaction of its own: two instances creating the same task - the loser reads the winner's. */
    private Upsert upsert(UUID firmId, UUID companyId, RecoveryTaskSource source, YearMonth month, RecoveryTaskOrigin origin,
                          String login) {
        try {
            return ownTransaction.execute(status -> upsertHere(firmId, companyId, source, month, origin, login));
        } catch (DataIntegrityViolationException e) {
            if (!DuplicateKeys.isDuplicateKey(e)) {
                throw e;
            }
            return new Upsert(taskRepository.findByScopeIdAndSourceAndPeriodStart(companyId, source, month.atDay(1)).orElseThrow(),
                    false);
        }
    }

    private Upsert upsertHere(UUID firmId, UUID companyId, RecoveryTaskSource source, YearMonth month, RecoveryTaskOrigin origin,
                              String login) {
        LocalDate start = month.atDay(1);
        LocalDate end = month.atEndOfMonth();
        Optional<RecoveryTask> existing = taskRepository.findByScopeIdAndSourceAndPeriodStart(companyId, source, start);
        if (existing.isPresent()) {
            RecoveryTask task = existing.get();
            if (task.isPending()) {
                return new Upsert(task, false);
            }
            task.requeue(origin, login, end);
            return new Upsert(taskRepository.saveAndFlush(task), true);
        }
        RecoveryTask created = RecoveryTask.queued(firmId, companyId, source, start, end, origin, ProviderKey.SIEG.value(), login);
        return new Upsert(taskRepository.saveAndFlush(created), true);
    }

    // ------------------------------------------------------------------ helpers

    private List<UUID> siegCompanies(UUID firmId) {
        Map<UUID, Set<PlanServiceEnum>> services = entitlement.currentServices(entitlement.schedulerToday());
        return companyRepository.findActiveIdsByFirm(firmId).stream()
                .filter(id -> CaptureEntitlement.sieg(services.getOrDefault(id, Set.of())))
                .toList();
    }

    static List<RecoveryTaskSource> sourcesOf(DocumentType type, CaptureSide side) {
        if (type == DocumentType.NFSE) {
            return List.of(RecoveryTaskSource.SIEG_NFSE);
        }
        if (side == CaptureSide.RECEIVED) {
            return List.of(RecoveryTaskSource.SIEG_NFE_RECEIVED);
        }
        if (side == CaptureSide.ISSUED) {
            return List.of(RecoveryTaskSource.SIEG_NFE_ISSUED);
        }
        return List.of(RecoveryTaskSource.SIEG_NFE_RECEIVED, RecoveryTaskSource.SIEG_NFE_ISSUED);
    }

    public static String sideOf(RecoveryTaskSource source) {
        return switch (source) {
            case SIEG_NFE_RECEIVED -> CaptureSide.RECEIVED.name();
            case SIEG_NFE_ISSUED -> CaptureSide.ISSUED.name();
            default -> null;
        };
    }

    public static String documentTypeOf(RecoveryTaskSource source) {
        return source == RecoveryTaskSource.SIEG_NFSE ? DocumentType.NFSE.name()
                : source == RecoveryTaskSource.EFISCO ? null : DocumentType.NFE.name();
    }

    /** {@code PENDING}, {@code DONE} or {@code FAILED} (a piece given up); the queue does not keep a running state. */
    public static String statusOf(RecoveryTask task) {
        return switch (task.getStatus()) {
            case PENDING -> "PENDING";
            case DONE -> "DONE";
            case SKIPPED -> "FAILED";
        };
    }
}
