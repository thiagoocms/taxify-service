package br.com.cshub.taxify.domain.capture.nsu;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * NSU-RN-10: the reconsulta of an NSU the provider did not deliver ({@code NOT_DELIVERED}). The first one is due
 * {@link #FIRST_DELAY} after the skip; each one that still finds nothing doubles the wait (10, 20, 40, 80 min...),
 * up to {@code TAXIFY_SIEG_NSU_MAX_RETRIES} attempts - after the last the row expires ({@code EXPIRED}). Pure.
 */
public final class NotDeliveredRetry {

    public static final Duration FIRST_DELAY = Duration.ofMinutes(5);
    /** Never more than this between two attempts, whatever the attempt number. */
    static final Duration MAX_DELAY = Duration.ofHours(12);

    private NotDeliveredRetry() {
    }

    /** When the first reconsulta is due, for an NSU skipped at {@code skippedAt}. */
    public static Instant firstAt(Instant skippedAt) {
        return skippedAt.plus(FIRST_DELAY);
    }

    /**
     * @param attemptsDone the reconsultas done, the one that has just found nothing included (at least 1)
     * @return when the next one is due, or empty when the attempts are over (the row expires)
     */
    public static Optional<Instant> next(int attemptsDone, int maxRetries, Instant now) {
        if (attemptsDone >= Math.max(1, maxRetries)) {
            return Optional.empty();
        }
        int shift = Math.min(Math.max(0, attemptsDone), 16);
        Duration wait = FIRST_DELAY.multipliedBy(1L << shift);
        return Optional.of(now.plus(wait.compareTo(MAX_DELAY) > 0 ? MAX_DELAY : wait));
    }
}
