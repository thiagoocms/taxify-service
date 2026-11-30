package br.com.cshub.taxify.integration.sieg;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Simple in-process sliding-window limiter to respect SIEG's published
 * limit of {@link SiegProperties#getMaxRequestsPerMinute()} requests/minute.
 * Blocks the calling thread (briefly) instead of letting the call fail with HTTP 429.
 *
 * <p>The window is 60 s plus {@link SiegProperties#getRateLimitMarginSeconds()}: SIEG counts the minute when the request
 * arrives, so a bare 60 s window lets a third call land inside SIEG's minute whenever the first one took longer to get
 * there. After a 429 or a 5xx, {@link #pauseFor} holds every SIEG call of the instance for the backoff (not only the
 * one retried), so the next companies do not hit the same refusal one after the other.
 */
@Component
public class SiegRateLimiter {

    private static final long MINUTE_MILLIS = 60_000L;

    private final SiegProperties properties;
    private final Deque<Long> callTimestamps = new ArrayDeque<>();
    private long pausedUntil;

    public SiegRateLimiter(SiegProperties properties) {
        this.properties = properties;
    }

    /** Takes a slot, waiting for one - the wait happens outside the monitor, so a waiting thread never holds the others. */
    public void acquire() {
        while (true) {
            long waitMillis = tryTake();
            if (waitMillis <= 0) {
                return;
            }
            sleep(waitMillis);
        }
    }

    /** 0 = a slot was taken now; otherwise how long to wait before asking again. */
    private synchronized long tryTake() {
        long windowMillis = MINUTE_MILLIS + Math.max(0, properties.getRateLimitMarginSeconds()) * 1000L;
        long now = System.currentTimeMillis();
        if (now < pausedUntil) {
            return pausedUntil - now;
        }
        while (!callTimestamps.isEmpty() && now - callTimestamps.peekFirst() >= windowMillis) {
            callTimestamps.pollFirst();
        }
        if (callTimestamps.size() < properties.getMaxRequestsPerMinute()) {
            callTimestamps.addLast(now);
            return 0;
        }
        return Math.max(windowMillis - (now - callTimestamps.peekFirst()), 10);
    }

    /** No SIEG call of this instance leaves before {@code delay} from now (a later pause already set is kept). */
    public synchronized void pauseFor(Duration delay) {
        if (delay == null || delay.isNegative() || delay.isZero()) {
            return;
        }
        pausedUntil = Math.max(pausedUntil, System.currentTimeMillis() + delay.toMillis());
    }

    /** Milliseconds until the pause of {@link #pauseFor} ends (0 = none). */
    public synchronized long pausedForMillis() {
        return Math.max(0, pausedUntil - System.currentTimeMillis());
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for SIEG rate limit window", e);
        }
    }
}
