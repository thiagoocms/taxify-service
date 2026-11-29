package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.RoutineGate;
import br.com.cshub.taxify.service.routine.RoutineRunReservation;
import br.com.cshub.taxify.service.routine.RoutineRunReservation.Reservation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * N2-RN-09: the daily run of the exit criterion ({@code TAXIFY_SIEG_NSU_PARALLEL_CHECK_CRON}, 06:30 of Recife) for every
 * firm in the parallel, reserved in {@code routine_runs} ({@code nsu-parallel-check}, per day): the other instance does
 * not run it. A blocked firm gets a {@code SKIPPED} day. The failure of one firm never stops the others. Every minute,
 * the runs the platform asked for ({@code QUEUED}), each taken by one instance only (conditional update). Reads the
 * Taxify only. Also the retention of the days (400).
 */
@Component
public class NsuParallelCheckScheduler {

    private static final Logger log = LoggerFactory.getLogger(NsuParallelCheckScheduler.class);
    static final String ROUTINE = "nsu-parallel-check";
    private static final int STALE_MINUTES = 60;
    private static final int RETENTION_DAYS = 400;

    private final NsuParallelCheckService checkService;
    private final NsuParallelCheckRepository checkRepository;
    private final NsuModeService modeService;
    private final FirmAccessService firmAccessService;
    private final RoutineRunReservation reservation;
    private final Clock clock;
    private final boolean enabled;
    /** One guard per routine: the minute queue never waits for (nor skips) the daily run, and the other way round. */
    private final AtomicBoolean dailyRunning = new AtomicBoolean(false);
    private final AtomicBoolean queueRunning = new AtomicBoolean(false);

    public NsuParallelCheckScheduler(NsuParallelCheckService checkService, NsuParallelCheckRepository checkRepository,
                                     NsuModeService modeService, FirmAccessService firmAccessService,
                                     RoutineRunReservation reservation, Clock clock,
                                     @Value("${taxify.sieg-nsu.parallel-check.enabled:true}") boolean enabled) {
        this.checkService = checkService;
        this.checkRepository = checkRepository;
        this.modeService = modeService;
        this.firmAccessService = firmAccessService;
        this.reservation = reservation;
        this.clock = clock;
        this.enabled = enabled;
    }

    @Scheduled(cron = "${taxify.sieg-nsu.parallel-check.cron:0 30 6 * * *}", zone = "America/Recife")
    public void daily() {
        if (!enabled || !modeService.globallyEnabled() || !dailyRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            runDaily();
        } catch (RuntimeException e) {
            log.warn("capture.nsu.parallel.check.run.failed error={}", SqlErrors.describe(e));
        } finally {
            dailyRunning.set(false);
        }
    }

    /** The day's run, if this instance gets the reservation. @return the firms evaluated (-1 = not this instance) */
    public int runDaily() {
        Optional<Reservation> reserved = reservation.reserve(ROUTINE, STALE_MINUTES);
        if (reserved.isEmpty()) {
            return -1;
        }
        List<Row> firms = modeService.activeFirms().stream()
                .filter(row -> modeService.modeOf(row) == NsuModeService.Mode.PARALLEL).toList();
        RoutineGate gate = firmAccessService.routineGate(ROUTINE).prefetch(firms.stream().map(Row::firmId).toList());
        int done = 0;
        int failed = 0;
        try {
            for (Row row : firms) {
                try {
                    checkService.run(row.firmId(), !gate.allowsFirm(row.firmId()));
                    done++;
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("capture.nsu.parallel.check.failed firmId={} error={}", row.firmId(), SqlErrors.describe(e));
                }
            }
            purge();
        } finally {
            reservation.finish(reserved.get(), done, failed);
        }
        return done;
    }

    /** The runs the platform asked for (N2-RN-09), once a minute. */
    @Scheduled(cron = "${taxify.sieg-nsu.parallel-check.queue-cron:15 * * * * *}", zone = "America/Recife")
    public void queued() {
        if (!enabled || !modeService.globallyEnabled() || !queueRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            runQueued();
        } catch (RuntimeException e) {
            log.warn("capture.nsu.parallel.check.queue.failed error={}", SqlErrors.describe(e));
        } finally {
            queueRunning.set(false);
        }
    }

    /**
     * @return the queued runs this instance did. A request taken by an instance that never finished it is taken again
     * after {@code STALE_MINUTES}, like the daily reservation. Whatever happens, the day keeps its last result.
     */
    public int runQueued() {
        int done = 0;
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime staleBefore = now.minusMinutes(STALE_MINUTES);
        for (NsuParallelCheckRepository.Queued queued : checkRepository.findQueued(staleBefore)) {
            if (checkRepository.claim(queued.id(), now, staleBefore) != 1) {
                continue; // another instance took it
            }
            try {
                if (queued.checkDate().equals(now.toLocalDate())) {
                    // empty = the firm left the parallel: nothing to evaluate
                    checkService.run(queued.firmId(), !firmAccessService.routineGate(ROUTINE).allowsFirm(queued.firmId()));
                    done++;
                }
            } catch (RuntimeException e) {
                log.warn("capture.nsu.parallel.check.failed firmId={} error={}", queued.firmId(), SqlErrors.describe(e));
            } finally {
                checkRepository.finishRequest(queued.id());
            }
        }
        return done;
    }

    private void purge() {
        try {
            checkRepository.purgeBefore(LocalDate.now(clock).minusDays(RETENTION_DAYS));
        } catch (RuntimeException e) {
            log.warn("capture.nsu.parallel.check.purge.failed error={}", SqlErrors.describe(e));
        }
    }
}
