package br.com.cshub.taxify.domain.capture.nsu;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * One day of the exit criterion of a firm's parallel (N2-RN-04 to 08), pure: the facts measured by the routine in, the
 * day's result and the failing checks out. Tolerance zero on C1 and C2 (P-N2-13); only counts, never a document.
 */
public final class ParallelCheck {

    /**
     * The day's result. {@code QUEUED} = the platform asked for the run and it did not happen yet, {@code RUNNING} = an
     * instance took it - neither is a result (never shown, never in the streak).
     */
    public enum Result {
        PASSED, FAILED, SKIPPED, QUEUED, RUNNING;

        public boolean evaluated() {
            return this == PASSED || this == FAILED || this == SKIPPED;
        }
    }

    /** C4: at most 11 failures in a row in the day (1 h of the 5-minute cron). */
    public static final int MAX_CONSECUTIVE_FAILURES = 11;
    /** C5: at least 95% of the day's ticks ended up to date. */
    public static final BigDecimal MIN_UP_TO_DATE_RATIO = new BigDecimal("0.9500");

    /**
     * What the routine measured for the day. {@code blocked}: the firm was read-only; {@code ticks} = 0: the NSU did not
     * run that day - both make the day {@code SKIPPED} (neither adds to nor resets the streak). {@code firstLoadDay}:
     * the first load was not over during the day, so C5 does not apply.
     */
    public record Facts(int onlyPeriodNfe, int onlyPeriodNfce, int onlyPeriodNfse, ParallelCountCheck.Shortfall counts,
                        int periodEventsFound, boolean firstLoadDone, boolean gapOpen, boolean streamFailing,
                        int maxConsecutiveFailures, int pendingReadFailures, int ticks, int ticksUpToDate,
                        boolean firstLoadDay, boolean blocked) {
    }

    /** The day's outcome, as stored in {@code nsu_parallel_checks}. {@code upToDateRatio}: 4 places, HALF_UP; null = no tick. */
    public record Outcome(Result result, int onlyPeriod, boolean streamHealthy, BigDecimal upToDateRatio, List<String> failingChecks) {
    }

    private ParallelCheck() {
    }

    public static Outcome evaluate(Facts facts) {
        int onlyPeriod = facts.onlyPeriodNfe() + facts.onlyPeriodNfce() + facts.onlyPeriodNfse();
        boolean healthy = facts.firstLoadDone() && !facts.gapOpen() && !facts.streamFailing()
                && facts.maxConsecutiveFailures() <= MAX_CONSECUTIVE_FAILURES && facts.pendingReadFailures() == 0;
        BigDecimal ratio = facts.ticks() <= 0 ? null
                : BigDecimal.valueOf(facts.ticksUpToDate()).divide(BigDecimal.valueOf(facts.ticks()), 4, RoundingMode.HALF_UP);
        if (facts.blocked() || facts.ticks() <= 0) {
            return new Outcome(Result.SKIPPED, onlyPeriod, healthy, ratio, List.of());
        }
        List<String> failing = new ArrayList<>();
        if (onlyPeriod > 0) {
            failing.add("C1");
        }
        if (facts.counts().total() > 0) {
            failing.add("C2");
        }
        if (facts.periodEventsFound() > 0) {
            failing.add("C3");
        }
        if (!healthy) {
            failing.add("C4");
        }
        if (!facts.firstLoadDay() && ratio.compareTo(MIN_UP_TO_DATE_RATIO) < 0) {
            failing.add("C5");
        }
        return new Outcome(failing.isEmpty() ? Result.PASSED : Result.FAILED, onlyPeriod, healthy, ratio, List.copyOf(failing));
    }
}
