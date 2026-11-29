package br.com.cshub.taxify.domain.capture.nsu;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * N2-RN-27: when the first load should end at the pace of the last measured cycle -
 * {@code end = now + lagNsu ÷ (lastCycleNsus ÷ lastCycleMs)}, rounded to the minute (half up). No measured cycle, a
 * cycle that moved nothing or nothing left = no estimate.
 */
public final class NsuFirstLoadEstimate {

    private static final BigDecimal MS_PER_MINUTE = BigDecimal.valueOf(60_000);

    private NsuFirstLoadEstimate() {
    }

    public static Instant estimatedEnd(Instant now, Long lagNsu, Integer lastCycleNsus, Integer lastCycleMs) {
        if (now == null || lagNsu == null || lagNsu <= 0 || lastCycleNsus == null || lastCycleNsus <= 0 || lastCycleMs == null
                || lastCycleMs <= 0) {
            return null;
        }
        long minutes = BigDecimal.valueOf(lagNsu).multiply(BigDecimal.valueOf(lastCycleMs))
                .divide(BigDecimal.valueOf(lastCycleNsus).multiply(MS_PER_MINUTE), 0, RoundingMode.HALF_UP).longValueExact();
        Instant atMinute = now.truncatedTo(ChronoUnit.MINUTES);
        boolean roundUp = Duration.between(atMinute, now).toSeconds() >= 30;
        return atMinute.plus(minutes + (roundUp ? 1 : 0), ChronoUnit.MINUTES);
    }
}
