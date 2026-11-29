package br.com.cshub.taxify.domain.capture.nsu;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * NSU-RN-07a, 08 and 10: how far the cursor goes after a batch {@code [from, to]}. With at least one NSU delivered the
 * cursor goes to the end of the batch: an NSU that did not come is skipped at once ({@code NSU_SKIPPED}, counted in
 * {@code skipped_nsu}) and recorded as {@code NOT_DELIVERED} for the reconsulta ({@link NotDeliveredRetry}) - a hole
 * never holds the stream. A batch with <b>nothing</b> delivered looks like the provider not answering, not like holes:
 * the cursor stays and the batch is asked again on the next ticks, up to {@code maxRetries} ticks in a row; on the last
 * one the whole batch is skipped. Pure.
 *
 * @param cursor          the new cursor
 * @param skipped         the NSUs given up in this batch, in order
 * @param missingCursor   the first NSU of an empty batch held for the next tick (null = none)
 * @param missingAttempts the ticks that batch came empty, this one included (0 = none held)
 */
public record NsuAdvance(long cursor, List<Long> skipped, Long missingCursor, int missingAttempts) {

    public NsuAdvance {
        skipped = List.copyOf(skipped);
    }

    /**
     * @param delivered       the NSUs of the batch that came (a complete batch = all of them)
     * @param missingCursor   the first NSU of the batch that came empty on the previous ticks (null = none)
     * @param missingAttempts how many ticks it came empty
     */
    public static NsuAdvance after(long from, long to, Set<Long> delivered, Long missingCursor, int missingAttempts,
                                   int maxRetries) {
        if (to < from) {
            throw new IllegalArgumentException("empty batch");
        }
        List<Long> skipped = new ArrayList<>();
        for (long nsu = from; nsu <= to; nsu++) {
            if (!delivered.contains(nsu)) {
                skipped.add(nsu);
            }
        }
        if (skipped.size() == to - from + 1) {
            int attempts = (missingCursor != null && missingCursor == from ? missingAttempts : 0) + 1;
            if (attempts < Math.max(1, maxRetries)) {
                return new NsuAdvance(from - 1, List.of(), from, attempts);
            }
        }
        return new NsuAdvance(to, skipped, null, 0);
    }

    /** The next batch after the cursor: {@code cursor + 1} up to {@code min(last, cursor + size)}; null = up to date. */
    public static long[] nextBatch(long cursor, long last, int size) {
        if (cursor >= last) {
            return null;
        }
        return new long[]{cursor + 1, Math.min(last, cursor + Math.max(1, size))};
    }
}
