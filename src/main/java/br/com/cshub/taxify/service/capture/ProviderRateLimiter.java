package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.enumerated.CaptureLane;
import br.com.cshub.taxify.repository.ProviderRateSlotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.ThreadLocalRandom;

/**
 * FD-RN-45, NSU-RN-11, NSU-RN-29: the per-minute limit of a provider lane (one endpoint) and credential, counted in
 * {@code provider_rate_slots} so two instances share it. Each acquisition runs in a transaction of its own (never the
 * caller's - a slot row locked by a long transaction would hold the other instance; each statement auto-commits); waiting for the next minute
 * happens on the caller's thread, outside any transaction (C1). Also the backoff of an HTTP 429: 1, 2, 4... up to 64 s
 * with jitter.
 */
@Service
public class ProviderRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(ProviderRateLimiter.class);
    static final long MAX_BACKOFF_SECONDS = 64;
    /** A lock timeout or deadlock on the minute's row is tried again this many times. */
    static final int LOCK_RETRIES = 3;

    /** How the limiter waits - a real sleep, replaced in tests. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final ProviderRateSlotRepository repository;
    private final TransactionTemplate ownTransaction;
    private final Clock clock;
    private Sleeper sleeper = Thread::sleep;

    public ProviderRateLimiter(ProviderRateSlotRepository repository, PlatformTransactionManager transactionManager, Clock clock) {
        this.repository = repository;
        this.clock = clock;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        // outside any transaction: each statement commits on its own (the INSERT IGNORE's lock is gone before the
        // UPDATE) - in one transaction two instances deadlock on the minute's row
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    /** Tests only: how the limiter waits. */
    public void setSleeper(Sleeper sleeper) {
        this.sleeper = sleeper;
    }

    /** One slot of the current minute (UTC); false = none left (the caller waits or stops). */
    public boolean tryAcquire(String providerKey, CaptureLane lane, String scopeKey, int limitPerMinute) {
        LocalDateTime minute = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MINUTES);
        for (int attempt = 1; ; attempt++) {
            try {
                Boolean acquired = ownTransaction.execute(status ->
                        repository.tryAcquire(providerKey, lane.name(), scopeKey, minute, Math.max(1, limitPerMinute)));
                return Boolean.TRUE.equals(acquired);
            } catch (org.springframework.dao.PessimisticLockingFailureException e) {
                if (attempt >= LOCK_RETRIES) {
                    throw e;
                }
            }
        }
    }

    /**
     * A slot, waiting for the next minutes while none is left, until {@code deadline}. Never inside a transaction of
     * the caller (it sleeps).
     *
     * @return false when the deadline came first
     */
    public boolean acquire(String providerKey, CaptureLane lane, String scopeKey, int limitPerMinute, Instant deadline) {
        while (true) {
            if (tryAcquire(providerKey, lane, scopeKey, limitPerMinute)) {
                return true;
            }
            Instant now = clock.instant();
            Instant nextMinute = now.truncatedTo(ChronoUnit.MINUTES).plus(1, ChronoUnit.MINUTES);
            if (!nextMinute.isBefore(deadline)) {
                return false;
            }
            if (!pause(nextMinute.toEpochMilli() - now.toEpochMilli() + 50)) {
                return false;
            }
        }
    }

    /** The wait after the {@code attempt}-th 429 in a row (1-based): 2^(attempt-1) s, at most 64 s, plus up to 20% jitter. */
    public static long backoffMillis(int attempt) {
        long seconds = Math.min(MAX_BACKOFF_SECONDS, 1L << Math.min(6, Math.max(0, attempt - 1)));
        long base = seconds * 1000;
        return base + ThreadLocalRandom.current().nextLong(0, base / 5 + 1);
    }

    /** @return false when the thread was interrupted (the caller stops) */
    public boolean pause(long millis) {
        try {
            sleeper.sleep(Math.max(0, millis));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.info("capture.rate.wait.interrupted");
            return false;
        }
    }

    /** Minute rows older than two days. */
    public int purgeOld() {
        return repository.purgeBefore(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).minusDays(2));
    }
}
