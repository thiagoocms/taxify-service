package br.com.cshub.taxify.domain.capture.nsu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * N2-RN-25: the order of the firms in an NSU tick (no I/O). First the firms <b>up to date</b> - the lag at most one day
 * of the account's NSUs ({@link NsuRange#density()}; at least {@code minimumLag}, so a tiny account is never "behind" by
 * a handful) - by lag, smallest first; then the firms in the <b>first load or behind</b>, also by lag (a stream that
 * never placed its cursor counts its whole range, or comes last without one). The caller runs every firm up to date and
 * at most {@code TAXIFY_SIEG_NSU_FIRST_LOADS_PER_INSTANCE} of the others: a firm up to date never waits for a first load.
 */
public final class NsuTickOrder {

    /**
     * One firm and what its stream says now (all null for a stream never run).
     *
     * @param streamId the stream (null = none yet)
     */
    public record Candidate(UUID firmId, String streamId, Long cursor, Long providerFirst, Long providerLast) {
    }

    /** The two groups, each in the order they run. */
    public record Plan(List<Candidate> upToDate, List<Candidate> behind) {
        public Plan {
            upToDate = List.copyOf(upToDate);
            behind = List.copyOf(behind);
        }
    }

    private NsuTickOrder() {
    }

    public static Plan plan(List<Candidate> candidates, long minimumLag) {
        List<Candidate> upToDate = new ArrayList<>();
        List<Candidate> behind = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (isUpToDate(candidate, minimumLag)) {
                upToDate.add(candidate);
            } else {
                behind.add(candidate);
            }
        }
        Comparator<Candidate> byLag = Comparator.comparingLong(NsuTickOrder::lag).thenComparing(c -> c.firmId().toString());
        upToDate.sort(byLag);
        behind.sort(byLag);
        return new Plan(upToDate, behind);
    }

    /** The lag for the order: the range beyond the cursor; without a cursor the whole range; unknown = last. */
    static long lag(Candidate candidate) {
        if (candidate.providerLast() == null) {
            return Long.MAX_VALUE;
        }
        if (candidate.cursor() == null) {
            long first = candidate.providerFirst() == null ? 0 : candidate.providerFirst();
            return Math.max(0, candidate.providerLast() - first + 1);
        }
        return Math.max(0, candidate.providerLast() - candidate.cursor());
    }

    static boolean isUpToDate(Candidate candidate, long minimumLag) {
        if (candidate.cursor() == null || candidate.providerLast() == null || candidate.providerFirst() == null
                || candidate.providerLast() < candidate.providerFirst()) {
            return false;
        }
        long oneDay = Math.max(Math.max(0, minimumLag), new NsuRange(candidate.providerFirst(), candidate.providerLast()).density());
        return lag(candidate) <= oneDay;
    }
}
