package br.com.cshub.taxify.integration.sieg;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * When and how long to wait before repeating a SIEG call that got a transient answer: 429 (too many requests) or
 * 502/503/504 (unavailable). {@link SiegProperties.TransientRetry}: at most {@code maxRetries} per call, waiting the
 * {@code Retry-After} SIEG sends (seconds or an HTTP date) or else {@code baseDelaySeconds} doubling, never longer than
 * {@code maxDelaySeconds}. The wait also pauses the instance's {@link SiegRateLimiter}, so no other SIEG call of the
 * instance goes out meanwhile - the retry never adds a burst on top of the refusal. No regra fiscal here.
 */
@Component
public class SiegTransientRetry {

    static final Set<Integer> TRANSIENT_STATUSES = Set.of(429, 502, 503, 504);
    private static final String RETRY_AFTER = "retry-after";

    /** The wait itself - replaced in the tests. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final SiegProperties.TransientRetry settings;
    private final SiegRateLimiter limiter;
    private final Clock clock;
    private final Sleeper sleeper;

    @Autowired
    public SiegTransientRetry(SiegProperties properties, SiegRateLimiter limiter, Clock clock) {
        this(properties.getTransientRetry(), limiter, clock, duration -> Thread.sleep(duration.toMillis()));
    }

    SiegTransientRetry(SiegProperties.TransientRetry settings, SiegRateLimiter limiter, Clock clock, Sleeper sleeper) {
        this.settings = settings;
        this.limiter = limiter;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /** No retry at all (the clients built without Spring, the old behavior). */
    public static SiegTransientRetry none() {
        SiegProperties.TransientRetry off = new SiegProperties.TransientRetry();
        off.setMaxRetries(0);
        return new SiegTransientRetry(off, null, Clock.systemUTC(), duration -> { });
    }

    /** A transient status and retries left ({@code retriesDone} already made for this call). */
    public boolean shouldRetry(int status, int retriesDone) {
        return TRANSIENT_STATUSES.contains(status) && retriesDone < Math.max(0, settings.getMaxRetries());
    }

    /** The wait before retry number {@code retriesDone + 1}: the Retry-After when valid, else the doubling backoff. */
    public Duration delay(int retriesDone, Map<String, Collection<String>> headers) {
        Duration max = Duration.ofSeconds(Math.max(1, settings.getMaxDelaySeconds()));
        Duration asked = retryAfter(headers);
        Duration wait = asked != null ? asked
                : Duration.ofSeconds(Math.max(1, settings.getBaseDelaySeconds())).multipliedBy(1L << Math.min(retriesDone, 10));
        if (wait.compareTo(max) > 0) {
            return max;
        }
        return wait.compareTo(Duration.ofSeconds(1)) < 0 ? Duration.ofSeconds(1) : wait;
    }

    /**
     * Waits {@code delay}, holding the instance's other SIEG calls too. False = interrupted (the call is not retried and
     * the interruption is kept).
     */
    public boolean await(Duration delay) {
        if (limiter != null) {
            limiter.pauseFor(delay);
        }
        try {
            sleeper.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** {@code Retry-After} in seconds or as an HTTP date; null when absent, unreadable or not in the future. */
    Duration retryAfter(Map<String, Collection<String>> headers) {
        if (headers == null) {
            return null;
        }
        String value = null;
        for (Map.Entry<String, Collection<String>> header : headers.entrySet()) {
            if (header.getKey() != null && RETRY_AFTER.equalsIgnoreCase(header.getKey()) && header.getValue() != null
                    && !header.getValue().isEmpty()) {
                value = header.getValue().iterator().next();
                break;
            }
        }
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        try {
            long seconds = Long.parseLong(text);
            return seconds > 0 ? Duration.ofSeconds(seconds) : null;
        } catch (NumberFormatException notSeconds) {
            try {
                Instant at = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                Duration until = Duration.between(clock.instant(), at);
                return until.isNegative() || until.isZero() ? null : until;
            } catch (DateTimeParseException notDate) {
                return null;
            }
        }
    }
}
