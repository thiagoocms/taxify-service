package br.com.cshub.taxify.domain.capture.nsu;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * NSU-RN-07a, 08 and 10: how far the cursor goes after a batch {@code [from, to]}. It only goes to the largest
 * contiguous NSU processed: the first NSU that did not come stops it. That NSU is asked again on the next ticks, up to
 * {@code maxRetries} ticks in a row; on the last one it is skipped ({@code NSU_SKIPPED}) and the scan goes on to the
 * next missing one, which starts its own count. Pure.
 *
 * @param cursor          the new cursor (the last contiguous NSU)
 * @param skipped         the NSUs given up in this batch
 * @param missingCursor   the first NSU still missing (null = none)
 * @param missingAttempts the ticks it has been asked for, this one included (0 = none missing)
 */
public record NsuAdvance(long cursor, List<Long> skipped, Long missingCursor, int missingAttempts) {

    public NsuAdvance {
        skipped = List.copyOf(skipped);
    }

    /**
     * @param delivered          the NSUs of the batch that came (a complete batch = all of them)
     * @param missingCursor      the NSU missing on the previous ticks (null = none)
     * @param missingAttempts    how many ticks it has been missing
     */
    public static NsuAdvance after(long from, long to, Set<Long> delivered, Long missingCursor, int missingAttempts,
                                   int maxRetries) {
        if (to < from) {
            throw new IllegalArgumentException("empty batch");
        }
        long cursor = from - 1;
        List<Long> skipped = new ArrayList<>();
        for (long nsu = from; nsu <= to; nsu++) {
            if (delivered.contains(nsu)) {
                cursor = nsu;
                continue;
            }
            int attempts = (missingCursor != null && missingCursor == nsu ? missingAttempts : 0) + 1;
            if (attempts >= Math.max(1, maxRetries)) {
                skipped.add(nsu);
                cursor = nsu;
                missingCursor = null;
                missingAttempts = 0;
                continue;
            }
            return new NsuAdvance(cursor, skipped, nsu, attempts);
        }
        return new NsuAdvance(cursor, skipped, null, 0);
    }

    /** The next batch after the cursor: {@code cursor + 1} up to {@code min(last, cursor + size)}; null = up to date. */
    public static long[] nextBatch(long cursor, long last, int size) {
        if (cursor >= last) {
            return null;
        }
        return new long[]{cursor + 1, Math.min(last, cursor + Math.max(1, size))};
    }
}
