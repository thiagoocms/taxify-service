package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.capture.nsu.NotDeliveredRetry;
import br.com.cshub.taxify.domain.capture.nsu.NsuAdvance;
import br.com.cshub.taxify.domain.capture.nsu.NsuCounters;
import br.com.cshub.taxify.domain.capture.nsu.NsuRange;
import br.com.cshub.taxify.domain.capture.nsu.NsuReach;
import br.com.cshub.taxify.domain.capture.nsu.NsuStartSearch;
import br.com.cshub.taxify.domain.capture.nsu.ReadFailure;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.enumerated.ReadFailureStatus;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.enumerated.CaptureLane;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.FiscalXmlKind;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelope;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelopeReader;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository.Stream;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.capture.CaptureEntitlement;
import br.com.cshub.taxify.service.capture.ProviderRateLimiter;
import br.com.cshub.taxify.service.capture.period.PeriodRequestService;
import br.com.cshub.taxify.service.routine.RoutineRunReservation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * One cycle of the NSU stream of a firm (NSU-RN-07 to 13, 22 to 25): the lease, the range (at most every
 * {@code rangeCheckMinutes}), the start-point search on the first load, on a gap and when the cursor fell behind the
 * month limit, then batches of 50 until the stream is up to date, the tick's budget ends, the lane has no slot or the
 * lease is lost. Every provider call happens outside any transaction (C1); each batch is stored and the cursor advanced
 * in one short transaction ({@link NsuLotWriter}). Logs carry only ids, NSU numbers and counts (NSU-RN-36).
 */
@Service
public class NsuCaptureService {

    private static final Logger log = LoggerFactory.getLogger(NsuCaptureService.class);

    /** Who takes the firm back to the parallel when its key changed (N2-RN-17). */
    static final String CREDENTIAL_CHANGED_ACTOR = "system:credential-changed";

    /** Why a cycle ran or not - the {@code nsu.status} of "Sincronizar agora" (NSU-RN-27). */
    public enum Status { DONE, BUSY, FAILED }

    /**
     * What one cycle did. {@code cursorFrom}/{@code cursorTo}: the cursor before and after; {@code upToDate}: nothing
     * left before the provider's last NSU; {@code failure}: the code of the failure that stopped it (null = none).
     */
    public record CycleResult(Status status, int fetched, int storedNew, int eventsStored, Long cursorFrom, Long cursorTo,
                              boolean upToDate, long durationMs, CaptureStreamCode failure) {

        static CycleResult busy() {
            return new CycleResult(Status.BUSY, 0, 0, 0, null, null, false, 0, null);
        }
    }

    /** How the cycle is run: the cron (with the search) or "Sincronizar agora" (no search, short budget). */
    public enum Trigger { SCHEDULED, SYNC_NOW }

    private final CursorCaptureProvider provider;
    private final FiscalXmlEnvelopeReader envelopeReader;
    private final CaptureStreamRepository streamRepository;
    private final CaptureStreamStatsRepository statsRepository;
    private final CompanyRepository companyRepository;
    private final FiscalDocumentRepository documentRepository;
    private final FirmIntegrationService firmIntegrationService;
    private final CaptureEntitlement entitlement;
    private final ProviderRateLimiter rateLimiter;
    private final NsuLotWriter lotWriter;
    private final PeriodRequestService periodRequests;
    private final NsuModeService modeService;
    private final CaptureReadFailureRepository failureRepository;
    private final UnsupportedRootTypes unsupportedRoots;
    private final NsuAlertService alertService;
    private final SiegNsuProperties properties;
    private final Clock clock;
    /** The instance part of each cycle's lease owner (diagnosis only); the owner itself is new on every cycle. */
    private final String instance;

    public NsuCaptureService(CursorCaptureProvider provider, FiscalXmlEnvelopeReader envelopeReader,
                             CaptureStreamRepository streamRepository, CaptureStreamStatsRepository statsRepository,
                             CompanyRepository companyRepository, FiscalDocumentRepository documentRepository,
                             FirmIntegrationService firmIntegrationService, CaptureEntitlement entitlement,
                             ProviderRateLimiter rateLimiter, NsuLotWriter lotWriter, PeriodRequestService periodRequests,
                             NsuModeService modeService, CaptureReadFailureRepository failureRepository,
                             UnsupportedRootTypes unsupportedRoots, NsuAlertService alertService, SiegNsuProperties properties,
                             Clock clock,
                             RoutineRunReservation reservation) {
        this.modeService = modeService;
        this.failureRepository = failureRepository;
        this.unsupportedRoots = unsupportedRoots;
        this.alertService = alertService;
        this.provider = provider;
        this.envelopeReader = envelopeReader;
        this.streamRepository = streamRepository;
        this.statsRepository = statsRepository;
        this.companyRepository = companyRepository;
        this.documentRepository = documentRepository;
        this.firmIntegrationService = firmIntegrationService;
        this.entitlement = entitlement;
        this.rateLimiter = rateLimiter;
        this.lotWriter = lotWriter;
        this.periodRequests = periodRequests;
        this.properties = properties;
        this.clock = clock;
        // the JVM's name cut short plus a random part: unique per run, so a shutdown only lets go of its own leases
        String id = reservation.instanceId();
        this.instance = (id.length() > 14 ? id.substring(0, 14) : id) + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * A lease owner of its own for each cycle (at most 60 characters): two cycles of the same instance (the cron and a
     * "Sincronizar agora" at the same time) never share a lease - the second one is BUSY.
     */
    private String newOwner() {
        return instance + "#" + UUID.randomUUID();
    }

    /**
     * On a graceful shutdown, the leases this instance still holds are given back (only its own, by the owner's prefix):
     * the next tick - of the new process or of the other instance - does not wait for them to expire. A cycle still
     * running here loses its lease and stops at its next batch (the cursor only moves with the lease, NSU-RN-08). Never
     * fails the shutdown.
     */
    /** The prefix of every lease owner of this instance (tests). */
    String leaseOwnerPrefix() {
        return instance + "#";
    }

    @EventListener(ContextClosedEvent.class)
    public void onContextClosed(ContextClosedEvent event) {
        // only the application's own context: a child context (a Feign client's) closing is no shutdown
        if (event.getApplicationContext().getParent() == null) {
            releaseOwnLeases();
        }
    }

    public void releaseOwnLeases() {
        try {
            int released = streamRepository.releaseOwnedBy(instance + "#");
            if (released > 0) {
                log.info("capture.nsu.lease.released streams={}", released);
            }
        } catch (RuntimeException e) {
            log.warn("capture.nsu.lease.release.failed error={}", SqlErrors.describe(e));
        }
    }

    public String providerKey() {
        return provider.providerKey();
    }

    /** One cycle of the firm's stream. Never throws: a failure is recorded on the stream and returned. */
    public CycleResult runCycle(UUID firmId, Trigger trigger) {
        return runCycle(firmId, trigger, null);
    }

    /**
     * One cycle that also ends at {@code hardDeadline} (N2-RN-26: the start of the tick + 270 s), whichever comes
     * first with its own budget. Null = the budget only.
     */
    public CycleResult runCycle(UUID firmId, Trigger trigger, Instant hardDeadline) {
        Ran ran = cycle(firmId, trigger, hardDeadline);
        if (ran == null) {
            return CycleResult.busy();
        }
        CycleResult result = recordEnd(firmId, trigger, ran);
        if (trigger == Trigger.SCHEDULED) {
            alertService.onCycleEnd(firmId); // N2-RN-41: the warning when the stream turned CRITICAL; never throws
        }
        return result;
    }

    /** A cycle that ran (not busy): its result, the stream as it started, the NSUs it moved and its lock waits. */
    private record Ran(CycleResult result, Stream stream, int movedNsus, int lockWaits) {
    }

    /**
     * N2-RN-27, 36 and 42, in two writes: the stream's pace, first load, failures in a row and cycles stuck on row locks
     * (one UPDATE), and the day's ticks and highest failures in a row (one upsert). A cycle whose batches waited on a row
     * lock without moving the cursor {@code TAXIFY_SIEG_NSU_LOCK_WAIT_CYCLES_TO_FAIL} times in a row becomes a failure
     * ({@code STORE_FAILED}, counted in {@code consecutive_failures}). Never fails the cycle.
     */
    private CycleResult recordEnd(UUID firmId, Trigger trigger, Ran ran) {
        CycleResult result = ran.result();
        Stream stream = ran.stream();
        boolean lockStuck = ran.lockWaits() > 0 && ran.movedNsus() == 0;
        boolean escalate = lockStuck && stream.lockWaitCycles() + 1 >= Math.max(1, properties.getLockWaitCyclesToFail());
        if (escalate && result.status() != Status.FAILED) {
            log.warn("capture.nsu.lock.wait.stuck streamId={} cycles={}", stream.id(), stream.lockWaitCycles() + 1);
            result = new CycleResult(Status.FAILED, result.fetched(), result.storedNew(), result.eventsStored(), result.cursorFrom(),
                    result.cursorTo(), result.upToDate(), result.durationMs(), CaptureStreamCode.STORE_FAILED);
        }
        boolean failed = result.status() == Status.FAILED;
        try {
            Instant at = clock.instant();
            streamRepository.recordCycleEnd(stream.id(), ran.movedNsus(), (int) Math.min(Integer.MAX_VALUE, result.durationMs()),
                    result.status() == Status.DONE && result.upToDate(), failed, lockStuck, escalate, at);
            int failuresInARow = failed ? stream.consecutiveFailures() + 1 : 0;
            if (trigger == Trigger.SCHEDULED || failuresInARow > 0) {
                statsRepository.recordTick(stream.id(), LocalDate.now(clock), trigger == Trigger.SCHEDULED ? 1 : 0,
                        trigger == Trigger.SCHEDULED && result.status() == Status.DONE && result.upToDate() ? 1 : 0,
                        failuresInARow, LocalDateTime.now(clock));
            }
        } catch (RuntimeException e) {
            log.warn("capture.nsu.outcome.failed firmId={} error={}", firmId, SqlErrors.describe(e));
        }
        return result;
    }

    /** @return null when another cycle holds the stream (busy) */
    private Ran cycle(UUID firmId, Trigger trigger, Instant hardDeadline) {
        long started = System.nanoTime();
        Instant budget = clock.instant().plusSeconds(trigger == Trigger.SYNC_NOW
                ? properties.getSyncNowBudgetSeconds() : properties.getTickBudgetSeconds());
        Instant deadline = hardDeadline != null && hardDeadline.isBefore(budget) ? hardDeadline : budget;
        Stream stream = streamRepository.ensureFirmStream(firmId, provider.providerKey(), RetrievalMode.NSU.name(), clock.instant());
        String credential = firmIntegrationService.getApiKey(firmId, IntegrationType.SIEG);
        if (credential == null) {
            streamRepository.recordFailure(stream.id(), CaptureStreamCode.CREDENTIAL_MISSING, clock.instant());
            return new Ran(new CycleResult(Status.FAILED, 0, 0, 0, stream.cursor(), stream.cursor(), false, elapsed(started),
                    CaptureStreamCode.CREDENTIAL_MISSING), stream, 0, 0);
        }
        Instant now = clock.instant();
        String owner = newOwner();
        if (streamRepository.reserve(stream.id(), owner, now, now.plusSeconds(properties.getLeaseSeconds())) != 1) {
            return null;
        }
        Stream held;
        try {
            held = checkCredential(firmId, stream, owner, credential);
        } catch (RuntimeException e) {
            // never a batch with a key the stream may not belong to: the cycle stops and the next one checks again
            streamRepository.release(stream.id(), owner);
            streamRepository.recordFailure(stream.id(), CaptureStreamCode.STORE_FAILED, clock.instant());
            log.warn("capture.nsu.credential.check.failed streamId={} error={}", stream.id(), SqlErrors.describe(e));
            return new Ran(new CycleResult(Status.FAILED, 0, 0, 0, stream.cursor(), stream.cursor(), false, elapsed(started),
                    CaptureStreamCode.STORE_FAILED), stream, 0, 0);
        }
        if (held == null) {
            streamRepository.release(stream.id(), owner);
            return null; // the lease was lost while resetting: another cycle has the stream
        }
        boolean credentialChanged = held != stream;
        stream = held;
        Cycle cycle = new Cycle(firmId, stream, credential, deadline, trigger, owner, credentialChanged);
        try {
            return cycle.ran(stream, cycle.run(started));
        } catch (CursorProviderException e) {
            cycle.flushPending();
            streamRepository.recordFailure(stream.id(), e.code(), clock.instant());
            log.info("capture.nsu.failed streamId={} code={}", stream.id(), e.code());
            if (e.code() == CaptureStreamCode.PROVIDER_AUTH_FAILED) {
                firmIntegrationService.markRefused(firmId, IntegrationType.SIEG, credential); // N2-RN-18 (c)
            }
            return cycle.ran(stream, cycle.result(Status.FAILED, started, e.code()));
        } catch (NsuStartSearch.SearchFailed e) {
            cycle.pending.searchRequests += e.probes();
            cycle.flushPending();
            streamRepository.recordFailure(stream.id(), CaptureStreamCode.NSU_SEARCH_FAILED, clock.instant());
            log.info("capture.nsu.search.failed streamId={} probes={}", stream.id(), e.probes());
            return cycle.ran(stream, cycle.result(Status.FAILED, started, CaptureStreamCode.NSU_SEARCH_FAILED));
        } catch (RuntimeException e) {
            cycle.flushPending();
            streamRepository.recordFailure(stream.id(), CaptureStreamCode.STORE_FAILED, clock.instant());
            log.warn("capture.nsu.cycle.failed streamId={} error={}", stream.id(), SqlErrors.describe(e));
            return cycle.ran(stream, cycle.result(Status.FAILED, started, CaptureStreamCode.STORE_FAILED));
        } finally {
            streamRepository.release(stream.id(), owner);
        }
    }

    /**
     * N2-RN-17, with the stream held: the fingerprint of the key read now against the one the stream walks with. An old
     * stream without one only records it (CT-N2-19); another one resets the stream before any batch, expires the read
     * failures of the old account and takes a firm out of the parallel back to {@code PARALLEL}. Without
     * CERT_ENCRYPTION_KEY there is no fingerprint and nothing is checked (today's behaviour).
     *
     * @return the stream to run (a new read after a reset; the same object when nothing changed), or null when the lease
     *         was lost meanwhile
     */
    private Stream checkCredential(UUID firmId, Stream stream, String owner, String credential) {
        String fingerprint = firmIntegrationService.fingerprint(credential);
        if (fingerprint == null || fingerprint.equals(stream.credentialFingerprint())) {
            return stream;
        }
        if (stream.credentialFingerprint() == null) {
            streamRepository.recordCredential(stream.id(), owner, fingerprint);
            return stream;
        }
        Instant now = clock.instant();
        if (streamRepository.resetForCredential(stream.id(), owner, stream.credentialFingerprint(), fingerprint, now) != 1) {
            return null;
        }
        log.info("capture.nsu.credential.changed streamId={}", stream.id());
        try {
            int expired = failureRepository.expireAll(stream.id(), now);
            if (expired > 0) {
                log.info("capture.nsu.credential.changed.read.failures streamId={} expired={}", stream.id(), expired);
            }
            if (modeService.backToParallel(firmId, CREDENTIAL_CHANGED_ACTOR)) {
                log.info("capture.nsu.credential.changed.parallel streamId={} firmId={}", stream.id(), firmId);
            }
        } catch (RuntimeException e) {
            log.warn("capture.nsu.credential.changed.followup.failed streamId={} error={}", stream.id(), SqlErrors.describe(e));
        }
        return streamRepository.findById(stream.id()).orElseThrow();
    }

    private long elapsed(long started) {
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }

    private static long millis(long nanos) {
        return Duration.ofNanos(nanos).toMillis();
    }

    /** The state of one cycle - one per call, never shared. */
    private final class Cycle {
        private final String owner;
        /** The stream started the cycle with a warning; {@code warned}: this cycle raised one (else it is cleared at the end). */
        private final boolean hadWarning;
        private boolean warned;
        private final UUID firmId;
        private final String streamId;
        private final String credential;
        private final Instant deadline;
        private final Trigger trigger;
        private final NsuReach reach;
        /** Everything the cycle counted (the tick's log line). */
        private final NsuCounters total = new NsuCounters();
        /** Counted and not written yet: the range and search calls (a batch writes its own with the advance). */
        private final NsuCounters pending = new NsuCounters();
        private final Long cursorFrom;
        private Long cursor;
        /** NSU-RN-10: the first NSU of a batch that came wholly empty, held for the next tick, and its ticks. */
        private Long missingCursor;
        private int missingAttempts;
        private NsuRange range;
        private Instant rangeCheckedAt;
        private boolean upToDate;
        private int fetched;
        private int storedNew;
        private int eventsStored;
        private NsuRouting.FirmCompanies companies;
        /** N2-RN-27: where the cycle's time went - provider calls, envelope + routing, the batch transactions. */
        private long downloadNanos;
        private long readNanos;
        private long storeNanos;
        /** Batches stored, and batches given back because a row lock was not granted (done again next tick). */
        private int lots;
        private int lockWaits;

        Cycle(UUID firmId, Stream stream, String credential, Instant deadline, Trigger trigger, String owner,
              boolean credentialChanged) {
            this.owner = owner;
            this.warned = credentialChanged; // N2-RN-17: the warning stays after this cycle
            this.hadWarning = stream.warningCode() != null;
            this.firmId = firmId;
            this.streamId = stream.id();
            this.credential = credential;
            this.deadline = deadline;
            this.trigger = trigger;
            this.cursor = stream.cursor();
            this.cursorFrom = stream.cursor();
            this.missingCursor = stream.missingCursor();
            this.missingAttempts = stream.missingAttempts();
            this.range = stream.providerFirst() == null || stream.providerLast() == null ? null
                    : new NsuRange(stream.providerFirst(), stream.providerLast());
            this.rangeCheckedAt = stream.rangeCheckedAt();
            this.reach = NsuReach.of(LocalDate.now(clock), properties.getStartMonthsBack(), ClockConfig.RECIFE);
        }

        CycleResult run(long started) {
            refreshRange();
            if (range == null) {
                return result(Status.FAILED, started, CaptureStreamCode.PROVIDER_UNAVAILABLE);
            }
            if (!placeCursor()) {
                return result(Status.FAILED, started, null);
            }
            companies = firmCompanies();
            while (clock.instant().isBefore(deadline) && renewLease()) {
                long[] batch = NsuAdvance.nextBatch(cursor, range.last(), properties.getBatchSize());
                if (batch == null) {
                    upToDate = true;
                    break;
                }
                if (!runBatch(batch[0], batch[1])) {
                    break;
                }
            }
            if (!upToDate && cursor != null && cursor >= range.last()) {
                upToDate = true;
            }
            if (trigger == Trigger.SCHEDULED) {
                reprocessReadFailures();
            }
            flushPending();
            if (!warned && hadWarning) {
                streamRepository.clearWarning(streamId, owner);
            }
            long ms = elapsed(started);
            if (total.fetched == 0 && total.searchRequests == 0 && lockWaits == 0) {
                // nothing to do (up to date): the line every 5 min only in DEBUG
                log.debug("capture.nsu.tick streamId={} scope=FIRM trigger={} cursor={} ms={}", streamId, trigger, cursor, ms);
            } else {
                log.info("capture.nsu.tick streamId={} scope=FIRM trigger={} cursorFrom={} cursorTo={} counters={} lots={}"
                                + " downloadMs={} readMs={} storeMs={} lockWaits={} ms={}", streamId, trigger, cursorFrom, cursor,
                        total, lots, millis(downloadNanos), millis(readNanos), millis(storeNanos), lockWaits, ms);
            }
            return result(Status.DONE, started, null);
        }

        /** N2-RN-27: the NSUs the batches moved the cursor (0 without a batch stored) - the pace of the cycle. */
        Ran ran(Stream stream, CycleResult result) {
            long moved = lots == 0 || cursor == null ? 0 : cursor - (cursorFrom == null ? cursor : cursorFrom);
            return new Ran(result, stream, (int) Math.min(Integer.MAX_VALUE, Math.max(0, moved)), lockWaits);
        }

        private <T> T timed(Supplier<T> call, boolean download) {
            long begin = System.nanoTime();
            try {
                return call.get();
            } finally {
                long spent = System.nanoTime() - begin;
                if (download) {
                    downloadNanos += spent;
                } else {
                    readNanos += spent;
                }
            }
        }

        CycleResult result(Status status, long started, CaptureStreamCode failure) {
            return new CycleResult(status, fetched, storedNew, eventsStored, cursorFrom, cursor, upToDate, elapsed(started), failure);
        }

        /** NSU-RN-07 (1): at most every {@code rangeCheckMinutes} (always on "Sincronizar agora", lane permitting). */
        private void refreshRange() {
            Instant now = clock.instant();
            boolean stale = range == null || rangeCheckedAt == null
                    || rangeCheckedAt.isBefore(now.minus(properties.getRangeCheckMinutes(), ChronoUnit.MINUTES));
            if (!stale && trigger != Trigger.SYNC_NOW) {
                return;
            }
            if (!rateLimiter.tryAcquire(provider.providerKey(), CaptureLane.NSU_RANGE, firmId.toString(),
                    properties.getRangePerMinute())) {
                return;
            }
            pending.requests++;
            NsuRange fresh = withBackoff(() -> provider.range(credential));
            streamRepository.recordRange(streamId, owner, fresh.first(), fresh.last(), clock.instant());
            range = fresh;
            rangeCheckedAt = clock.instant();
        }

        /**
         * NSU-RN-09, 22, 24: the first load, a gap and a cursor behind the limit are placed by the search; on "Sincronizar
         * agora" the search never runs (a stream that needs it is left to the cron).
         *
         * @return false when the cursor could not be placed now
         */
        private boolean placeCursor() {
            boolean firstLoad = cursor == null;
            boolean gap = !firstLoad && range.expiredAfter(cursor);
            long daysSinceLimit = ChronoUnit.DAYS.between(reach.limitDay(), LocalDate.now(clock));
            boolean behind = !firstLoad && !gap && range.behind(cursor, daysSinceLimit, properties.getStartMarginDays());
            if (!firstLoad && !gap && !behind) {
                return true;
            }
            if (trigger == Trigger.SYNC_NOW) {
                return !firstLoad && !gap;
            }
            NsuStartSearch.Result found = NsuStartSearch.search(range, reach.limitInstant(), properties.getSearchProbeLimit(),
                    this::probe);
            pending.searchRequests += found.probes();
            long margin = range.margin(properties.getStartMarginDays(), properties.getStartMarginMin());
            long start = NsuStartSearch.startCursor(range, found.point(), margin);
            if (!firstLoad && !gap && start <= cursor) {
                flushPending();
                return true; // behind, but the start point is not ahead of the cursor: goes on as it is
            }
            Long gapFrom = firstLoad ? null : cursor + 1;
            Long gapTo = firstLoad ? null : start;
            CaptureStreamCode warning = firstLoad ? null : gap ? CaptureStreamCode.NSU_GAP : CaptureStreamCode.NSU_REPOSITIONED;
            warned |= warning != null;
            if (!firstLoad) {
                pending.repositionedNsus += (int) Math.min(Integer.MAX_VALUE, Math.max(0, start - cursor));
            }
            if (streamRepository.reposition(streamId, owner, cursor, start, gapFrom, gapTo, found.point(), reach.limitDay(),
                    warning, clock.instant()) != 1) {
                log.info("capture.nsu.lease.lost streamId={}", streamId);
                return false;
            }
            if (gap) {
                log.info("capture.nsu.gap streamId={} from={} to={}", streamId, gapFrom, gapTo);
                int tasks = periodRequests.enqueueNsuGap(firmId, reach.months(YearMonth.now(clock)));
                log.info("capture.nsu.gap.recovery streamId={} tasks={}", streamId, tasks);
            } else if (!firstLoad) {
                log.info("capture.nsu.repositioned streamId={} from={} to={}", streamId, gapFrom, gapTo);
            }
            cursor = start;
            missingCursor = null;
            missingAttempts = 0;
            flushPending();
            return true;
        }

        /** One NSU of the search: its reference instant, nothing stored (NSU-RN-22). */
        private Optional<Instant> probe(long nsu) {
            if (!rateLimiter.acquire(provider.providerKey(), CaptureLane.NSU_SINGLE, firmId.toString(),
                    properties.getSinglePerMinute(), deadline.plusSeconds(properties.getLeaseSeconds() / 2))) {
                throw new CursorProviderException(CaptureStreamCode.RATE_LIMITED, null);
            }
            Optional<byte[]> xml = withBackoff(() -> provider.single(credential, nsu));
            if (xml.isEmpty()) {
                return Optional.empty();
            }
            FiscalXmlEnvelope envelope = envelopeReader.read(xml.get());
            boolean dated = envelope.kind().isDocument() || envelope.kind() == FiscalXmlKind.EVENT;
            return dated ? Optional.ofNullable(envelope.reference()) : Optional.empty();
        }

        /** @return false when the tick must stop (no slot, lost lease, failure) */
        private boolean runBatch(long from, long to) {
            if (!rateLimiter.acquire(provider.providerKey(), CaptureLane.NSU_BATCH, firmId.toString(),
                    properties.getBatchPerMinute(), deadline)) {
                return false;
            }
            NsuCounters batchCounters = new NsuCounters();
            List<Long> numbers = new ArrayList<>();
            for (long nsu = from; nsu <= to; nsu++) {
                numbers.add(nsu);
            }
            batchCounters.requests++;
            List<byte[]> xmls = timed(() -> withBackoff(() -> provider.batch(credential, numbers)), true);
            Set<Long> delivered = new HashSet<>();
            // N2-RN-30: the NSU of each XML, known only when it came from a single call (the ZIP does not say)
            List<Long> xmlNsus = null;
            if (xmls.size() >= numbers.size()) {
                delivered.addAll(numbers);
            } else {
                // NSU-RN-07a: the ZIP does not say which NSU each file is - ask them one by one
                xmls = new ArrayList<>();
                xmlNsus = new ArrayList<>();
                for (long nsu : numbers) {
                    if (!rateLimiter.acquire(provider.providerKey(), CaptureLane.NSU_SINGLE, firmId.toString(),
                            properties.getSinglePerMinute(), deadline)) {
                        pending.requests += batchCounters.requests;
                        return false;
                    }
                    batchCounters.requests++;
                    Optional<byte[]> one = timed(() -> withBackoff(() -> provider.single(credential, nsu)), true);
                    if (one.isPresent()) {
                        delivered.add(nsu);
                        xmls.add(one.get());
                        xmlNsus.add(nsu);
                    }
                }
            }
            batchCounters.fetched += xmls.size();
            List<byte[]> fetchedXmls = xmls;
            List<Long> fetchedNsus = xmlNsus;
            NsuCounters routingCounters = batchCounters;
            List<ReadFailure> lotFailures = new ArrayList<>();
            List<NsuLotWriter.Routed> routed = timed(() -> route(fetchedXmls, fetchedNsus, routingCounters, lotFailures), false);
            // NSU-RN-10: a missing NSU is skipped at once (the cycle goes on) and recorded for the reconsulta
            NsuAdvance advance = NsuAdvance.after(from, to, delivered, missingCursor, missingAttempts, properties.getMaxRetries());
            for (long nsu : advance.skipped()) {
                lotFailures.add(new ReadFailure(ReadFailureReason.NOT_DELIVERED, null, nsu, null));
            }
            NsuLotWriter.Lot lot = new NsuLotWriter.Lot(from, to, lotFailures);
            batchCounters.skippedNsu += advance.skipped().size();
            CaptureStreamCode warning = advance.skipped().isEmpty() ? null : CaptureStreamCode.NSU_SKIPPED;
            warned |= warning != null;
            long storeBegin = System.nanoTime();
            try {
                // a copy: the counters of a batch that rolls back are not the ones of its retry
                batchCounters = lotWriter.store(streamId, owner, cursor, advance, routed, lot, DocumentSourceKey.SIEG, warning,
                        batchCounters.copy(), LocalDate.now(clock), clock.instant(), LocalDateTime.now(clock));
            } catch (NsuLotWriter.CursorConflict e) {
                pending.requests += batchCounters.requests;
                log.info("capture.nsu.cursor.conflict streamId={}", streamId);
                return false;
            } catch (RuntimeException e) {
                if (e instanceof DataIntegrityViolationException && DuplicateKeys.isDuplicateKey(e)) {
                    // CT-NSU-32: another instance or an upload stored the same key at the same time - done again next tick
                    pending.requests += batchCounters.requests;
                    log.info("capture.nsu.batch.retry streamId={} reason=duplicate", streamId);
                    return false;
                }
                if (SqlErrors.isLockWait(e)) {
                    // another transaction holds a row of the batch (e.g. the period mode's event sweep on the same note):
                    // transient - done again next tick, never counted towards the isolation that would skip documents
                    pending.requests += batchCounters.requests;
                    lockWaits++;
                    log.info("capture.nsu.batch.retry streamId={} from={} reason=lock_wait error={} ms={}", streamId, from,
                            SqlErrors.describe(e), millis(System.nanoTime() - storeBegin));
                    return false;
                }
                if (!isolate(from, advance, routed, lot, batchCounters, e)) {
                    return false;
                }
            } finally {
                storeNanos += System.nanoTime() - storeBegin;
            }
            lots++;
            streamRepository.clearBatchFailure(streamId);
            if (!advance.skipped().isEmpty()) {
                log.info("capture.nsu.skipped streamId={} nsus={}", streamId, advance.skipped());
            }
            total.add(batchCounters);
            fetched += batchCounters.fetched;
            storedNew += batchCounters.storedNew;
            eventsStored += batchCounters.eventsStored;
            cursor = advance.cursor();
            missingCursor = advance.missingCursor();
            missingAttempts = advance.missingAttempts();
            return advance.missingCursor() == null; // a wholly empty batch held: the provider is not answering, stop
        }

        /**
         * A batch that does not store (not a conflict): the failure is recorded (code of the list, the class only in the
         * log) and the batch is done again next tick. After {@code maxRetries} failures of the same batch in a row, its
         * documents go one by one, each in its own transaction: the one that keeps failing is skipped (counted in
         * {@code parse_errors} and {@code skipped_nsu}, {@code NSU_SKIPPED}) and the cursor goes on - a poisoned XML never
         * holds the stream forever. A failure of everything (storage down) never advances.
         *
         * @return true when the batch was stored this way and the cursor moved
         */
        private boolean isolate(long from, NsuAdvance advance, List<NsuLotWriter.Routed> routed, NsuLotWriter.Lot lot,
                                NsuCounters batchCounters, RuntimeException failure) {
            pending.requests += batchCounters.requests;
            int attempts = streamRepository.recordBatchFailure(streamId, from, CaptureStreamCode.STORE_FAILED, clock.instant());
            log.warn("capture.nsu.batch.failed streamId={} from={} attempts={} error={}", streamId, from, attempts,
                    SqlErrors.describe(failure));
            if (attempts < Math.max(1, properties.getMaxRetries())) {
                return false;
            }
            NsuCounters isolated = batchCounters.copy();
            isolated.requests = 0;
            int failed = 0;
            List<ReadFailure> lotFailures = new ArrayList<>(lot.failures());
            for (NsuLotWriter.Routed item : routed) {
                try {
                    lotWriter.storeOne(item, DocumentSourceKey.SIEG, isolated);
                } catch (RuntimeException e) {
                    if (SqlErrors.isLockWait(e)) {
                        // a locked row is no poisoned XML: never skipped - the batch is done again next tick
                        lockWaits++;
                        log.info("capture.nsu.batch.retry streamId={} from={} reason=lock_wait error={}", streamId, from,
                                SqlErrors.describe(e));
                        return false;
                    }
                    failed++;
                    lotFailures.add(ReadFailure.of(ReadFailureReason.STORE_SKIPPED, null));
                    log.warn("capture.nsu.document.skipped streamId={} error={}", streamId, SqlErrors.describe(e));
                }
            }
            if (!routed.isEmpty() && failed == routed.size()) {
                return false; // nothing stored: not a document of its own - the stream waits
            }
            isolated.parseErrors += failed;
            isolated.skippedNsu += failed;
            CaptureStreamCode warning = failed > 0 || !advance.skipped().isEmpty() ? CaptureStreamCode.NSU_SKIPPED : null;
            warned |= warning != null;
            try {
                lotWriter.advanceOnly(streamId, owner, cursor, advance, warning, isolated,
                        new NsuLotWriter.Lot(lot.from(), lot.to(), lotFailures), LocalDate.now(clock), clock.instant(),
                        LocalDateTime.now(clock));
            } catch (NsuLotWriter.CursorConflict e) {
                log.info("capture.nsu.cursor.conflict streamId={}", streamId);
                return false;
            }
            batchCounters.storedNew = isolated.storedNew;
            batchCounters.duplicated = isolated.duplicated;
            batchCounters.parseErrors = isolated.parseErrors;
            batchCounters.eventsStored = isolated.eventsStored;
            batchCounters.oldEventsApplied = isolated.oldEventsApplied;
            batchCounters.skippedNsu = isolated.skippedNsu;
            batchCounters.requests = 0;
            return true;
        }

        /**
         * N2-RN-32: after the normal batches, the read failures asked for by the platform (or recorded by an older reader),
         * up to {@code TAXIFY_SIEG_NSU_READ_FAILURE_REPROCESS_PER_TICK} lots, with the stream still held by this cycle.
         * A lot already outside the provider's window is closed without a call. The cursor never moves. Never fails the
         * cycle.
         */
        private final Set<String> closedThisTick = new HashSet<>();

        private void reprocessReadFailures() {
            int perTick = properties.getReadFailureReprocessPerTick();
            if (perTick <= 0 || range == null) {
                return;
            }
            long began = System.nanoTime();
            int tried = 0;
            int resolved = 0;
            int stillFailing = 0;
            int ignored = 0;
            int expired = 0;
            try {
                expired = failureRepository.expireBefore(streamId, range.first(), clock.instant());
                for (CaptureReadFailureRepository.Row row : failureRepository.findDue(streamId, FiscalXmlEnvelopeReader.VERSION,
                        properties.isReadFailureAutoReprocess(), perTick, clock.instant())) {
                    if (closedThisTick.contains(row.id())) {
                        continue; // closed with the lot row that was just reprocessed
                    }
                    if (!clock.instant().isBefore(deadline) || !renewLease()) {
                        break;
                    }
                    ReadFailureStatus status = reprocessOne(row);
                    if (status == null) {
                        break; // no slot left in the lane: the rest next tick
                    }
                    tried++;
                    switch (status) {
                        case RESOLVED -> resolved++;
                        case STILL_FAILING -> stillFailing++;
                        case IGNORED_TYPE -> ignored++;
                        default -> expired++;
                    }
                }
            } catch (RuntimeException e) {
                log.warn("capture.nsu.read.reprocess.failed streamId={} error={}", streamId, SqlErrors.describe(e));
            }
            if (tried > 0 || expired > 0) {
                log.info("capture.nsu.read.reprocess streamId={} lots={} resolved={} stillFailing={} ignored={} expired={} ms={}",
                        streamId, tried, resolved, stillFailing, ignored, expired, millis(System.nanoTime() - began));
            }
        }

        /** @return the state the failure got, or null when the lane had no slot (nothing changed) */
        private ReadFailureStatus reprocessOne(CaptureReadFailureRepository.Row row) {
            if (ReadFailureReason.UNKNOWN_ROOT.name().equals(row.reason()) && unsupportedRoots.contains(row.rootElement())) {
                failureRepository.finishAttempt(row.id(), ReadFailureStatus.IGNORED_TYPE, FiscalXmlEnvelopeReader.VERSION,
                        clock.instant());
                return ReadFailureStatus.IGNORED_TYPE;
            }
            List<Long> numbers = new ArrayList<>();
            if (row.nsu() != null) {
                numbers.add(row.nsu());
            } else {
                for (long nsu = row.lotFrom(); nsu <= row.lotTo(); nsu++) {
                    numbers.add(nsu);
                }
            }
            NsuCounters counters = new NsuCounters();
            List<byte[]> xmls = new ArrayList<>();
            List<Long> xmlNsus = new ArrayList<>();
            for (long nsu : numbers) {
                if (!rateLimiter.acquire(provider.providerKey(), CaptureLane.NSU_SINGLE, firmId.toString(),
                        properties.getSinglePerMinute(), deadline)) {
                    pending.requests += counters.requests;
                    return null;
                }
                counters.requests++;
                Optional<byte[]> one = timed(() -> withBackoff(() -> provider.single(credential, nsu)), true);
                if (one.isPresent()) {
                    xmls.add(one.get());
                    xmlNsus.add(nsu);
                }
            }
            counters.fetched += xmls.size();
            if (xmls.isEmpty() && ReadFailureReason.NOT_DELIVERED.name().equals(row.reason())) {
                return notDeliveredAgain(row, counters);
            }
            List<ReadFailure> failing = new ArrayList<>();
            List<NsuLotWriter.Routed> routed = timed(() -> route(xmls, xmlNsus, counters, failing), false);
            // the same documents were counted when they were first read
            counters.parseErrors = 0;
            // N2-RN-32: a lot with two broken documents has two rows but is asked for once - they close together
            List<String> siblings = row.nsu() == null
                    ? failureRepository.findOpenLotRowIds(streamId, row.lotFrom(), row.lotTo(), row.id()) : List.of();
            boolean clean = lotWriter.storeReprocessed(streamId, row, siblings, routed, failing, counters, DocumentSourceKey.SIEG,
                    LocalDate.now(clock), clock.instant(), LocalDateTime.now(clock));
            closedThisTick.addAll(siblings);
            total.add(counters);
            return clean ? ReadFailureStatus.RESOLVED : ReadFailureStatus.STILL_FAILING;
        }

        /**
         * NSU-RN-10: the reconsulta of an NSU not delivered found nothing again - the next one later (the wait doubles),
         * or the row expires after {@code TAXIFY_SIEG_NSU_MAX_RETRIES} attempts. The cursor never moves.
         */
        private ReadFailureStatus notDeliveredAgain(CaptureReadFailureRepository.Row row, NsuCounters counters) {
            pending.requests += counters.requests;
            Instant now = clock.instant();
            Instant next = NotDeliveredRetry.next(row.attempts() + 1, properties.getMaxRetries(), now).orElse(null);
            failureRepository.retryNotDelivered(row.id(), next, FiscalXmlEnvelopeReader.VERSION, now);
            return next == null ? ReadFailureStatus.EXPIRED : ReadFailureStatus.STILL_FAILING;
        }

        /** The lease for one more batch; false = lost (another instance took the stream). */
        private boolean renewLease() {
            Instant now = clock.instant();
            if (streamRepository.renew(streamId, owner, now, now.plusSeconds(properties.getLeaseSeconds())) == 1) {
                return true;
            }
            log.info("capture.nsu.lease.lost streamId={}", streamId);
            return false;
        }

        /**
         * @param nsus     the NSU of each XML (same order) when known, else null
         * @param failures receives the documents that were not read (N2-RN-29, 30), with the reason and root element only
         */
        private List<NsuLotWriter.Routed> route(List<byte[]> xmls, List<Long> nsus, NsuCounters batchCounters,
                                                List<ReadFailure> failures) {
            List<FiscalXmlEnvelope> envelopes = new ArrayList<>(xmls.size());
            Set<String> keys = new HashSet<>();
            for (byte[] xml : xmls) {
                FiscalXmlEnvelope envelope = envelopeReader.read(xml);
                envelopes.add(envelope);
                if (envelope.kind() == FiscalXmlKind.EVENT && envelope.accessKey() != null) {
                    keys.add(envelope.accessKey());
                }
            }
            Map<String, Set<UUID>> holders = holders(keys);
            List<NsuLotWriter.Routed> routed = new ArrayList<>();
            for (int i = 0; i < xmls.size(); i++) {
                FiscalXmlEnvelope envelope = envelopes.get(i);
                NsuRouting.Decision decision = NsuRouting.route(envelope, reach, companies,
                        envelope.accessKey() == null ? Set.of() : holders.getOrDefault(envelope.accessKey(), Set.of()));
                switch (decision.outcome()) {
                    case STORE, EVENT, OLD_EVENT -> routed.add(new NsuLotWriter.Routed(xmls.get(i), decision, nsus == null ? null : nsus.get(i)));
                    case UNMATCHED -> batchCounters.unmatched++;
                    case TOO_OLD -> batchCounters.discardedTooOld++;
                    case CFE -> batchCounters.unsupportedCfe++;
                    case UNSUPPORTED -> batchCounters.unsupportedOther++;
                    case UNSUPPORTED_CTE_OS -> batchCounters.unsupportedCteOs++;
                    case UNREADABLE -> {
                        ReadFailure failure = decision.failure();
                        if (failure.reason() == ReadFailureReason.UNKNOWN_ROOT && unsupportedRoots.contains(failure.rootElement())) {
                            batchCounters.unsupportedOther++; // N2-RN-34: a known unsupported type, not a read failure
                        } else {
                            batchCounters.parseErrors++;
                            failures.add(nsus == null ? failure : failure.withNsu(nsus.get(i)));
                            log.info("capture.nsu.parse.error streamId={} reason={} rootElement={}", streamId, failure.reason(),
                                    failure.rootElement());
                        }
                    }
                }
            }
            return routed;
        }

        private Map<String, Set<UUID>> holders(Set<String> keys) {
            Map<String, Set<UUID>> holders = new HashMap<>();
            Set<UUID> ids = companies.all();
            if (keys.isEmpty() || ids.isEmpty()) {
                return holders;
            }
            for (Object[] row : documentRepository.findHolders(ids, keys)) {
                holders.computeIfAbsent((String) row[1], key -> new HashSet<>()).add((UUID) row[0]);
            }
            return holders;
        }

        /** NSU-RN-03: the active companies of the firm entitled to the SIEG capture, by document digits (two queries). */
        private NsuRouting.FirmCompanies firmCompanies() {
            Map<UUID, Set<PlanServiceEnum>> services = entitlement.currentServices(entitlement.schedulerToday());
            NsuRouting.FirmCompanies result = new NsuRouting.FirmCompanies();
            Map<UUID, LocalDate> createdOn = new HashMap<>();
            for (Company company : companyRepository.findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc(firmId)) {
                if (Boolean.FALSE.equals(company.getActive()) || company.getDocument() == null
                        || !CaptureEntitlement.sieg(services.getOrDefault(company.getId(), Set.of()))) {
                    continue;
                }
                result.add(DocumentNumbers.onlyDigits(company.getDocument().getNumber()), company.getId());
                createdOn.put(company.getId(), company.getCreatedDate() == null ? null : company.getCreatedDate().toLocalDate());
            }
            if (trigger == Trigger.SCHEDULED) {
                enqueueNewCompanies(createdOn);
            }
            return result;
        }

        /** NSU-RN-13: companies created after the NSU was turned on get their first load by the period mode. */
        private void enqueueNewCompanies(Map<UUID, LocalDate> createdOn) {
            try {
                LocalDate nsuOnSince = modeService.row(firmId).map(FirmCaptureProviderRepository.Row::validFrom).orElse(null);
                int tasks = periodRequests.enqueueNewCompanies(firmId, createdOn, nsuOnSince, reach.months(YearMonth.now(clock)));
                if (tasks > 0) {
                    log.info("capture.nsu.new.companies streamId={} tasks={}", streamId, tasks);
                }
            } catch (RuntimeException e) {
                log.warn("capture.nsu.new.companies.failed streamId={} error={}", streamId, SqlErrors.describe(e));
            }
        }

        /** NSU-RN-11: an HTTP 429 waits 1, 2, 4... s (with jitter), outside any transaction, then tries again. */
        private <T> T withBackoff(Supplier<T> call) {
            int attempt = 0;
            while (true) {
                try {
                    return call.get();
                } catch (CursorProviderException e) {
                    if (!e.rateLimited() || ++attempt > properties.getRateLimitedRetries()) {
                        throw e;
                    }
                    streamRepository.recordWarning(streamId, CaptureStreamCode.RATE_LIMITED);
                    warned = true;
                    long wait = ProviderRateLimiter.backoffMillis(attempt);
                    // never past the cycle's budget, and the lease is renewed before going on
                    if (clock.instant().plusMillis(wait).isAfter(deadline) || !rateLimiter.pause(wait) || !renewLease()) {
                        throw e;
                    }
                }
            }
        }

        /** Writes what is pending (auto-commit, never with a batch) and moves it to the total. */
        void flushPending() {
            try {
                statsRepository.add(streamId, LocalDate.now(clock), pending, LocalDateTime.now(clock));
            } catch (RuntimeException e) {
                log.warn("capture.nsu.stats.failed streamId={} error={}", streamId, SqlErrors.describe(e));
            }
            total.add(pending);
            pending.requests = 0;
            pending.searchRequests = 0;
            pending.repositionedNsus = 0;
        }
    }
}
