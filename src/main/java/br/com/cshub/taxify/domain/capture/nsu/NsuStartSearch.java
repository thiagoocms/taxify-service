package br.com.cshub.taxify.domain.capture.nsu;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * NSU-RN-22: the first NSU whose reference date (NSU-RN-25) is on or after the limit, by binary search over
 * {@code [first, last]}, reading one document per step and storing nothing. An NSU without a usable date (CF-e,
 * unreadable XML, NSU that does not come) does not decide: the next neighbour is probed, up to {@code probeLimit}
 * neighbours per step; none dated = {@link SearchFailed}. Pure - the probe is the provider call.
 *
 * <p>Undated NSUs between the middle and the dated neighbour go with the side the neighbour decides: before an old
 * document they count as old, before a recent one they count as recent (the cursor starts a little earlier, which the
 * age filter and the margin absorb).
 */
public final class NsuStartSearch {

    /** One probe: the reference instant of the document at the NSU, empty when it gives none. */
    @FunctionalInterface
    public interface Probe {
        Optional<Instant> referenceOf(long nsu);
    }

    /**
     * {@code point}: the first NSU on or after the limit ({@code last + 1} when every document is older);
     * {@code probes}: the provider calls the search made (the {@code search_requests} counter).
     */
    public record Result(long point, int probes) {
    }

    /** {@code probes}: the calls made before giving up. */
    public static final class SearchFailed extends RuntimeException {
        private final int probes;

        public SearchFailed(int probes) {
            super("no NSU with a usable date near the middle of the search");
            this.probes = probes;
        }

        public int probes() {
            return probes;
        }
    }

    private NsuStartSearch() {
    }

    public static Result search(NsuRange range, Instant limit, int probeLimit, Probe probe) {
        Objects.requireNonNull(limit, "limit");
        Objects.requireNonNull(probe, "probe");
        long low = range.first();
        long high = range.last() + 1;
        int probes = 0;
        while (low < high) {
            long middle = low + (high - low) / 2;
            Instant dated = null;
            long at = middle;
            for (int tried = 0; tried < Math.max(1, probeLimit) && at < high; tried++, at++) {
                probes++;
                Optional<Instant> reference = probe.referenceOf(at);
                if (reference.isPresent()) {
                    dated = reference.get();
                    break;
                }
            }
            if (dated == null) {
                if (at >= high) {
                    // nothing dated up to the top of the half: those NSUs go with the upper half
                    high = middle;
                    continue;
                }
                throw new SearchFailed(probes);
            }
            if (dated.isBefore(limit)) {
                low = at + 1;
            } else {
                high = middle;
            }
        }
        return new Result(low, probes);
    }

    /**
     * NSU-RN-22 (4): the cursor the stream starts from - one margin before the point ({@code point - margin - 1}),
     * never below the provider's first NSU minus one (CT-NSU-13: 787,000 - 7,233 - 1 = 779,766; CT-NSU-06: 300 - 20 - 1
     * = 279).
     */
    public static long startCursor(NsuRange range, long point, long margin) {
        return Math.max(range.first() - 1, point - Math.max(0, margin) - 1);
    }
}
