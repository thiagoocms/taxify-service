package br.com.cshub.taxify.domain.stateportal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * How long a session of the e-Fisco lasts, from the extension's telemetry (Tony, 2026-12-03). Pure: the sessions come in.
 * <ul>
 *   <li>The duration is an interval: minimum = last OK − start; maximum = end detected − start; median and p90 of each.</li>
 *   <li>The kind of expiry: by IDLENESS (the end comes ~X min after the last request, whatever the total) or by
 *       ABSOLUTE time (the end comes ~Y min after the start, whatever the activity). With at least
 *       {@value #MIN_SESSIONS} ended sessions, the one with the smaller relative spread (IQR / median) of
 *       {@code idle_before_end} and {@code duration_max} wins, with its median as the estimate.</li>
 * </ul>
 */
public final class SessionDurationStats {

    public static final int MIN_SESSIONS = 10;

    public enum ExpiryKind { IDLE, ABSOLUTE, INSUFFICIENT_DATA }

    /** One session, in seconds from its start; null = not known. */
    public record Sample(Long durationMinSeconds, Long durationMaxSeconds, Long idleBeforeEndSeconds) {
    }

    public record Percentiles(Long median, Long p90) {
    }

    /**
     * @param estimateMinutes X (IDLE) or Y (ABSOLUTE); null without enough data
     * @param idleSpread      IQR / median of idle_before_end (null without enough data)
     * @param durationSpread  IQR / median of duration_max (null without enough data)
     */
    public record Expiry(ExpiryKind kind, Long estimateMinutes, Double idleSpread, Double durationSpread, int sessions) {
    }

    private SessionDurationStats() {
    }

    public static Percentiles durationMin(List<Sample> samples) {
        return percentiles(values(samples, 0));
    }

    public static Percentiles durationMax(List<Sample> samples) {
        return percentiles(values(samples, 1));
    }

    public static Expiry expiry(List<Sample> samples) {
        List<Long> idle = new ArrayList<>();
        List<Long> duration = new ArrayList<>();
        for (Sample sample : samples) {
            if (sample.idleBeforeEndSeconds() != null && sample.durationMaxSeconds() != null) {
                idle.add(sample.idleBeforeEndSeconds());
                duration.add(sample.durationMaxSeconds());
            }
        }
        if (idle.size() < MIN_SESSIONS) {
            return new Expiry(ExpiryKind.INSUFFICIENT_DATA, null, null, null, idle.size());
        }
        Collections.sort(idle);
        Collections.sort(duration);
        double idleSpread = spread(idle);
        double durationSpread = spread(duration);
        boolean byIdle = idleSpread <= durationSpread;
        long medianSeconds = byIdle ? percentile(idle, 50) : percentile(duration, 50);
        return new Expiry(byIdle ? ExpiryKind.IDLE : ExpiryKind.ABSOLUTE, Math.round(medianSeconds / 60.0),
                round(idleSpread), round(durationSpread), idle.size());
    }

    static Percentiles percentiles(List<Long> values) {
        if (values.isEmpty()) {
            return new Percentiles(null, null);
        }
        Collections.sort(values);
        return new Percentiles(percentile(values, 50), percentile(values, 90));
    }

    /** Nearest-rank percentile of a sorted list. */
    static long percentile(List<Long> sorted, int p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.size());
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, rank - 1)));
    }

    /** IQR / median; a median of 0 gives an infinite spread unless the IQR is also 0. */
    static double spread(List<Long> sorted) {
        long median = percentile(sorted, 50);
        long iqr = percentile(sorted, 75) - percentile(sorted, 25);
        if (median <= 0) {
            return iqr == 0 ? 0 : Double.MAX_VALUE;
        }
        return (double) iqr / median;
    }

    private static Double round(double value) {
        return value == Double.MAX_VALUE ? null : Math.round(value * 1000) / 1000.0;
    }

    private static List<Long> values(List<Sample> samples, int which) {
        List<Long> values = new ArrayList<>();
        for (Sample sample : samples) {
            Long value = which == 0 ? sample.durationMinSeconds() : sample.durationMaxSeconds();
            if (value != null && value >= 0) {
                values.add(value);
            }
        }
        return values;
    }
}
