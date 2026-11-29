package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.capture.nsu.NsuReach;
import br.com.cshub.taxify.domain.capture.nsu.ParallelCheck;
import br.com.cshub.taxify.domain.capture.nsu.ParallelCountCheck;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.enumerated.RecoveryTaskOrigin;
import br.com.cshub.taxify.enumerated.RecoveryTaskStatus;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository.CheckRow;
import br.com.cshub.taxify.repository.RecoveryTaskRepository;
import br.com.cshub.taxify.service.capture.CaptureEntitlement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The daily run of the exit criterion for one firm in the parallel (N2-RN-04 to 09): measures the facts of the window
 * (the months of the NSU's reach, documents first seen more than 24 h before the run) and the stream's counters of the
 * previous day, evaluates them ({@link ParallelCheck}) and replaces the day's row. A fixed number of queries per firm,
 * whatever its number of companies. Reads the Taxify only - never calls the SIEG.
 */
@Service
public class NsuParallelCheckService {

    private static final Logger log = LoggerFactory.getLogger(NsuParallelCheckService.class);
    static final String ACTOR = "system:nsu-parallel-check";

    private final NsuModeService modeService;
    private final NsuParallelCheckRepository checkRepository;
    private final CaptureStreamRepository streamRepository;
    private final CaptureStreamStatsRepository statsRepository;
    private final CaptureReadFailureRepository failureRepository;
    private final CompanyRepository companyRepository;
    private final CaptureEntitlement entitlement;
    private final RecoveryTaskRepository taskRepository;
    private final CursorCaptureProvider provider;
    private final SiegNsuProperties properties;
    private final Clock clock;

    public NsuParallelCheckService(NsuModeService modeService, NsuParallelCheckRepository checkRepository,
                                   CaptureStreamRepository streamRepository, CaptureStreamStatsRepository statsRepository,
                                   CaptureReadFailureRepository failureRepository,
                                   CompanyRepository companyRepository, CaptureEntitlement entitlement,
                                   RecoveryTaskRepository taskRepository, CursorCaptureProvider provider,
                                   SiegNsuProperties properties, Clock clock) {
        this.modeService = modeService;
        this.checkRepository = checkRepository;
        this.streamRepository = streamRepository;
        this.statsRepository = statsRepository;
        this.failureRepository = failureRepository;
        this.companyRepository = companyRepository;
        this.entitlement = entitlement;
        this.taskRepository = taskRepository;
        this.provider = provider;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * The day's run of the firm. {@code blocked}: the firm is read-only (the day is SKIPPED). Empty = the firm is not in
     * the parallel (nothing written).
     */
    public Optional<CheckRow> run(UUID firmId, boolean blocked) {
        long started = System.nanoTime();
        Optional<Row> row = modeService.row(firmId);
        if (row.isEmpty() || modeService.modeOf(row.get()) != NsuModeService.Mode.PARALLEL) {
            return Optional.empty();
        }
        LocalDateTime runAt = LocalDateTime.now(clock);
        LocalDate today = runAt.toLocalDate();
        ParallelCheck.Facts facts = facts(firmId, row.get(), runAt, blocked);
        ParallelCheck.Outcome outcome = ParallelCheck.evaluate(facts);
        ParallelCountCheck.Shortfall counts = facts.counts();
        CheckRow check = new CheckRow(null, firmId, today, outcome.result().name(), outcome.onlyPeriod(), facts.onlyPeriodNfe(),
                facts.onlyPeriodNfce(), facts.onlyPeriodNfse(), counts.total(), counts.nfe(), counts.nfce(), counts.countsMissing(),
                counts.cteDiff(), facts.periodEventsFound(), outcome.streamHealthy(), outcome.upToDateRatio(),
                facts.pendingReadFailures(), outcome.failingChecks().isEmpty() ? null : String.join(",", outcome.failingChecks()));
        checkRepository.upsert(check, ACTOR, runAt);
        log.info("capture.nsu.parallel.check firmId={} result={} failing={} ms={}", firmId, outcome.result(),
                outcome.failingChecks(), (System.nanoTime() - started) / 1_000_000);
        return Optional.of(check);
    }

    private ParallelCheck.Facts facts(UUID firmId, Row row, LocalDateTime runAt, boolean blocked) {
        LocalDate today = runAt.toLocalDate();
        LocalDate evaluatedDay = today.minusDays(1);
        NsuReach reach = NsuReach.of(today, properties.getStartMonthsBack(), ClockConfig.RECIFE);
        List<YearMonth> months = reach.months(YearMonth.from(today));
        LocalDateTime from = reach.limitMonth().atDay(1).atStartOfDay();
        List<UUID> companies = siegCompanies(firmId);
        LocalDate nsuOnSince = row.validFrom() == null ? today : row.validFrom();

        Map<String, Integer> onlyPeriod = checkRepository.onlyPeriodByType(companies, from, runAt, runAt.minusHours(24), nsuOnSince);
        ParallelCountCheck.Shortfall counts = ParallelCountCheck.evaluate(companies, months,
                checkRepository.providerCounts(companies, months), checkRepository.deliveredByNsu(companies, from, runAt), runAt);

        Optional<CaptureStreamRepository.Stream> stream = streamRepository.findFirmStream(firmId, provider.providerKey(),
                RetrievalMode.NSU.name());
        CaptureStreamStatsRepository.DayCounters day = stream.map(s -> statsRepository.day(s.id(), evaluatedDay))
                .orElse(new CaptureStreamStatsRepository.DayCounters(0, 0, 0, 0));
        LocalDate firstLoadDoneOn = stream.map(CaptureStreamRepository.Stream::firstLoadDoneAt)
                .map(at -> at.atZone(ClockConfig.RECIFE).toLocalDate()).orElse(null);
        boolean gapOpen = taskRepository.countByAccountingFirmIdAndOriginAndStatusAndDeletedIsFalse(firmId,
                RecoveryTaskOrigin.NSU_GAP, RecoveryTaskStatus.PENDING) > 0;
        boolean failing = stream.map(s -> s.failureCode() != null).orElse(true);
        // N2-RN-07a: pending for more than 48 h or failing again (the ones the developer must look at)
        int readFailures = stream.map(s -> failureRepository.openCounts(List.of(s.id()), clock.instant().minus(Duration.ofHours(48)))
                .get(s.id())).map(open -> open.pendingOverLimit() + open.stillFailing()).orElse(0);
        return new ParallelCheck.Facts(onlyPeriod.getOrDefault("NFE", 0), onlyPeriod.getOrDefault("NFCE", 0),
                onlyPeriod.getOrDefault("NFSE", 0), counts, day.periodEventsFound(), firstLoadDoneOn != null, gapOpen, failing,
                day.maxConsecutiveFailures(), readFailures, day.ticks(), day.ticksUpToDate(),
                firstLoadDoneOn == null || !firstLoadDoneOn.isBefore(evaluatedDay), blocked);
    }

    /** The firm's active companies with the SIEG capture in the plan (the ones the NSU distributes to, NSU-RN-03). */
    private List<UUID> siegCompanies(UUID firmId) {
        Map<UUID, Set<PlanServiceEnum>> services = entitlement.currentServices(entitlement.schedulerToday());
        List<UUID> ids = new ArrayList<>();
        for (Company company : companyRepository.findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc(firmId)) {
            if (!Boolean.FALSE.equals(company.getActive())
                    && CaptureEntitlement.sieg(services.getOrDefault(company.getId(), Set.of()))) {
                ids.add(company.getId());
            }
        }
        return ids;
    }
}
