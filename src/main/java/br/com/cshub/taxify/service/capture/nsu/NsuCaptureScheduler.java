package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.capture.nsu.NsuTickOrder;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository.Stream;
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
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
    /** N2-RN-26: the cron's period - a tick longer than this is an overrun. */
    static final long OVERRUN_MILLIS = 300_000;

    private final NsuModeService modeService;
    private final NsuCaptureService captureService;
    private final FirmAccessService firmAccessService;
    private final ProviderRateLimiter rateLimiter;
    private final CaptureStreamStatsRepository statsRepository;
    private final CaptureReadFailureRepository failureRepository;
    private final CaptureStreamRepository streamRepository;
    private final SiegNsuProperties properties;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public NsuCaptureScheduler(NsuModeService modeService, NsuCaptureService captureService, FirmAccessService firmAccessService,
                               ProviderRateLimiter rateLimiter, CaptureStreamStatsRepository statsRepository,
                               CaptureReadFailureRepository failureRepository, CaptureStreamRepository streamRepository,
                               SiegNsuProperties properties, Clock clock) {
        this.streamRepository = streamRepository;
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

    /**
     * N2-RN-25, 26: the firms up to date first (smallest lag first), then at most
     * {@code TAXIFY_SIEG_NSU_FIRST_LOADS_PER_INSTANCE} firms in the first load or behind - one the other instance holds
     * (BUSY) does not use the turn, the next one is tried. Every cycle ends by the tick's hard deadline; the firms left
     * out wait their turn ({@code first_load_waiting_at}, health {@code FIRST_LOAD_WAITING}). A tick longer than the
     * cron's period is logged ({@code capture.nsu.tick.overrun}): the sign for running the firms in parallel.
     */
    void runAll() {
        Instant tickStart = clock.instant();
        Instant hardDeadline = tickStart.plusSeconds(Math.max(1, properties.getTickHardDeadlineSeconds()));
        List<Row> firms = modeService.activeFirms();
        // the situation of every firm in one query, not one per firm
        RoutineGate gate = firmAccessService.routineGate("sieg-nsu").prefetch(firms.stream().map(Row::firmId).toList());
        List<UUID> allowed = firms.stream().map(Row::firmId).filter(gate::allowsFirm).toList();
        NsuTickOrder.Plan plan = NsuTickOrder.plan(candidates(allowed), properties.getBatchSize());
        for (NsuTickOrder.Candidate firm : plan.upToDate()) {
            if (!clock.instant().isBefore(hardDeadline)) {
                log.info("capture.nsu.tick.deadline firmId={}", firm.firmId());
                continue;
            }
            run(firm.firmId(), hardDeadline);
        }
        int turns = Math.max(0, properties.getFirstLoadsPerInstance());
        List<NsuTickOrder.Candidate> waiting = new ArrayList<>();
        for (NsuTickOrder.Candidate firm : plan.behind()) {
            if (turns == 0 || !clock.instant().isBefore(hardDeadline)) {
                waiting.add(firm);
                continue;
            }
            NsuCaptureService.CycleResult result = run(firm.firmId(), hardDeadline);
            if (result != null && result.status() != NsuCaptureService.Status.BUSY) {
                turns--;
            }
        }
        markWaiting(waiting, tickStart);
        gate.logSkipped();
        housekeeping();
        long ms = Duration.between(tickStart, clock.instant()).toMillis();
        if (ms > OVERRUN_MILLIS) {
            log.warn("capture.nsu.tick.overrun firms={} ms={}", allowed.size(), ms);
        }
    }

    /** One firm's cycle; one firm's failure never stops the others. @return null when it threw */
    private NsuCaptureService.CycleResult run(UUID firmId, Instant hardDeadline) {
        try {
            return captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED, hardDeadline);
        } catch (RuntimeException e) {
            log.warn("capture.nsu.firm.failed firm={} error={}", firmId, SqlErrors.describe(e));
            return null;
        }
    }

    /** What each firm's stream says now - one query for all of them. */
    private List<NsuTickOrder.Candidate> candidates(List<UUID> firmIds) {
        Map<UUID, Stream> streams = new HashMap<>();
        try {
            for (Stream stream : streamRepository.findFirmStreams(firmIds, captureService.providerKey(), RetrievalMode.NSU.name())) {
                streams.put(UUID.fromString(stream.scopeId()), stream);
            }
        } catch (RuntimeException e) {
            // never a reason to skip the tick: without the streams every firm goes in the given order, as before
            log.warn("capture.nsu.tick.order.unavailable error={}", SqlErrors.describe(e));
        }
        List<NsuTickOrder.Candidate> candidates = new ArrayList<>(firmIds.size());
        for (UUID firmId : firmIds) {
            Stream stream = streams.get(firmId);
            candidates.add(stream == null ? new NsuTickOrder.Candidate(firmId, null, null, null, null)
                    : new NsuTickOrder.Candidate(firmId, stream.id(), stream.cursor(), stream.providerFirst(), stream.providerLast()));
        }
        return candidates;
    }

    /** N2-RN-25: the firms that did not get a turn this tick (a stream is created for one that never ran). */
    private void markWaiting(List<NsuTickOrder.Candidate> waiting, Instant tickStart) {
        if (waiting.isEmpty()) {
            return;
        }
        try {
            List<String> ids = new ArrayList<>(waiting.size());
            for (NsuTickOrder.Candidate firm : waiting) {
                ids.add(firm.streamId() != null ? firm.streamId()
                        : streamRepository.ensureFirmStream(firm.firmId(), captureService.providerKey(), RetrievalMode.NSU.name(),
                        clock.instant()).id());
            }
            streamRepository.markWaiting(ids, tickStart, clock.instant());
            ids.forEach(id -> log.info("capture.nsu.first.load.waiting streamId={}", id));
        } catch (RuntimeException e) {
            log.warn("capture.nsu.first.load.waiting.failed error={}", SqlErrors.describe(e));
        }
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
