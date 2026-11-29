package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import br.com.cshub.taxify.service.capture.ProviderRateLimiter;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.RoutineGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The NSU tick (NSU-RN-07, 26): every {@code TAXIFY_SIEG_NSU_CRON} (Recife), one cycle per firm with the NSU on, on a
 * virtual thread so the shared scheduler thread is never held. Off by default ({@code TAXIFY_SIEG_NSU_ENABLED}); a run
 * still going is not doubled on the instance ({@link AtomicBoolean}), and the other instance is kept off each firm's
 * stream by its lease. A blocked firm is skipped and its cursor stays where it is (NSU-RN-18); one firm's failure never
 * stops the others.
 */
@Component
public class NsuCaptureScheduler {

    private static final Logger log = LoggerFactory.getLogger(NsuCaptureScheduler.class);
    static final int STATS_RETENTION_DAYS = 400;
    /** N2-RN-33: failures closed longer ago than this are deleted. */
    static final int READ_FAILURE_RETENTION_DAYS = 180;

    private final NsuModeService modeService;
    private final NsuCaptureService captureService;
    private final FirmAccessService firmAccessService;
    private final ProviderRateLimiter rateLimiter;
    private final CaptureStreamStatsRepository statsRepository;
    private final CaptureReadFailureRepository failureRepository;
    private final SiegNsuProperties properties;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public NsuCaptureScheduler(NsuModeService modeService, NsuCaptureService captureService, FirmAccessService firmAccessService,
                               ProviderRateLimiter rateLimiter, CaptureStreamStatsRepository statsRepository,
                               CaptureReadFailureRepository failureRepository,
                               SiegNsuProperties properties, Clock clock) {
        this.modeService = modeService;
        this.captureService = captureService;
        this.firmAccessService = firmAccessService;
        this.rateLimiter = rateLimiter;
        this.statsRepository = statsRepository;
        this.failureRepository = failureRepository;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${taxify.sieg-nsu.cron:0 */5 * * * *}", zone = "America/Recife")
    public void tick() {
        if (!properties.isEnabled()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            log.info("capture.nsu.still.running - tick skipped");
            return;
        }
        Thread.ofVirtual().name("sieg-nsu").start(() -> {
            try {
                runAll();
            } catch (RuntimeException e) {
                log.warn("capture.nsu.run.failed error={}", SqlErrors.describe(e));
            } finally {
                running.set(false);
            }
        });
    }

    void runAll() {
        List<Row> firms = modeService.activeFirms();
        // the situation of every firm in one query, not one per firm
        RoutineGate gate = firmAccessService.routineGate("sieg-nsu").prefetch(firms.stream().map(Row::firmId).toList());
        for (Row firm : firms) {
            if (!gate.allowsFirm(firm.firmId())) {
                continue;
            }
            try {
                captureService.runCycle(firm.firmId(), NsuCaptureService.Trigger.SCHEDULED);
            } catch (RuntimeException e) {
                log.warn("capture.nsu.firm.failed firm={} error={}", firm.firmId(), SqlErrors.describe(e));
            }
        }
        gate.logSkipped();
        housekeeping();
    }

    private void housekeeping() {
        try {
            rateLimiter.purgeOld();
            statsRepository.purgeBefore(LocalDate.now(clock).minusDays(STATS_RETENTION_DAYS));
            failureRepository.purgeClosedBefore(clock.instant().minus(Duration.ofDays(READ_FAILURE_RETENTION_DAYS)));
        } catch (RuntimeException e) {
            log.warn("capture.nsu.housekeeping.failed error={}", SqlErrors.describe(e));
        }
    }
}
