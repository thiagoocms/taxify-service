package br.com.cshub.taxify.domain.stateportal;

import br.com.cshub.taxify.enumerated.CollectionDayStatus;
import br.com.cshub.taxify.enumerated.CollectionGranularity;
import br.com.cshub.taxify.enumerated.CollectionRunType;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The plan of one company and model for a run of the collector (spec 2026-12-04, PES-RN-20a, 21, 27, 28). Pure: the
 * cursor rows of the company come in, the ranges to query go out. A day without a row is {@code PENDING}.
 * <ul>
 *   <li>The window of the initial load: today − {@code initialLoadDays} to yesterday.</li>
 *   <li>Every PENDING day of the window, plus the reread of yesterday and the {@code rereadDays} days before it (the
 *       notes transmitted late); a {@code TOO_MANY_RESULTS} day is not queried again.</li>
 *   <li>An {@link CollectionRunType#INTRADAY} round asks only today, up to now; today never becomes DONE on its day.</li>
 *   <li>Contiguous days in ranges of up to 7 days ({@code WEEK}), or one day when the company had to go down before.</li>
 * </ul>
 */
public final class CollectionPlanner {

    public static final int WEEK_DAYS = 7;
    public static final int PAGE_SIZE = 25;
    /** The base of the daily average of the estimate (PES-RN-28). */
    public static final int AVERAGE_BASE_DAYS = 56;

    public record Range(LocalDate from, LocalDate to) {

        public int days() {
            return (int) ChronoUnit.DAYS.between(from, to) + 1;
        }
    }

    /**
     * @param ranges         what to query, in date order
     * @param pendingDays    PENDING days before today (the delay of the company and model)
     * @param pendingRanges  the ranges of the pending days only (the estimate counts these)
     */
    public record Plan(List<Range> ranges, int pendingDays, List<Range> pendingRanges, CollectionGranularity preferred) {

        public boolean empty() {
            return ranges.isEmpty();
        }
    }

    /** One cursor row of the company and model. */
    public record DayRow(CollectionDayStatus status, CollectionGranularity granularity) {
    }

    private CollectionPlanner() {
    }

    public static Plan plan(Map<LocalDate, DayRow> rows, LocalDate today, int initialLoadDays, int rereadDays,
                            CollectionRunType runType) {
        CollectionGranularity preferred = preferred(rows);
        LocalDate yesterday = today.minusDays(1);
        LocalDate start = today.minusDays(initialLoadDays);
        TreeSet<LocalDate> pending = new TreeSet<>();
        for (LocalDate day = start; !day.isAfter(yesterday); day = day.plusDays(1)) {
            DayRow row = rows.get(day);
            if (row == null || row.status() == CollectionDayStatus.PENDING) {
                pending.add(day);
            }
        }
        List<Range> pendingRanges = group(pending, preferred);
        if (runType == CollectionRunType.INTRADAY) {
            return new Plan(List.of(new Range(today, today)), pending.size(), pendingRanges, preferred);
        }
        TreeSet<LocalDate> days = new TreeSet<>(pending);
        for (LocalDate day = yesterday.minusDays(rereadDays); !day.isAfter(yesterday); day = day.plusDays(1)) {
            DayRow row = rows.get(day);
            if (!day.isBefore(start) && (row == null || row.status() != CollectionDayStatus.TOO_MANY_RESULTS)) {
                days.add(day);
            }
        }
        return new Plan(group(days, preferred), pending.size(), pendingRanges, preferred);
    }

    /**
     * PES-RN-21 (correção do QA, 04/12): a model of an eligible company without any history (no outgoing note in 90 days
     * from any origin, no import) still enters the plan, so notes that exist only in the e-Fisco are found - but weekly:
     * only the PENDING days of the window, grouped by week, and only once a week has piled up (7 pending days, or a
     * pending day older than 7 days). No re-reading, never in the smaller round (INTRADAY). The first note found gives the
     * model a coverage, and from then on it follows {@link #plan} (the normal rhythm).
     */
    public static Plan discovery(Map<LocalDate, DayRow> rows, LocalDate today, int initialLoadDays, CollectionRunType runType) {
        LocalDate yesterday = today.minusDays(1);
        TreeSet<LocalDate> pending = new TreeSet<>();
        for (LocalDate day = today.minusDays(initialLoadDays); !day.isAfter(yesterday); day = day.plusDays(1)) {
            DayRow row = rows.get(day);
            if (row == null || row.status() == CollectionDayStatus.PENDING) {
                pending.add(day);
            }
        }
        List<Range> pendingRanges = group(pending, CollectionGranularity.WEEK);
        boolean weekPiledUp = pending.size() >= WEEK_DAYS
                || (!pending.isEmpty() && pending.first().isBefore(today.minusDays(WEEK_DAYS)));
        if (runType == CollectionRunType.INTRADAY || !weekPiledUp) {
            return new Plan(List.of(), pending.size(), pendingRanges, CollectionGranularity.WEEK);
        }
        return new Plan(pendingRanges, pending.size(), pendingRanges, CollectionGranularity.WEEK);
    }

    /** PES-RN-20a: a company that had to go down starts at the level that worked (DAY or HALF_DAY → by day). */
    static CollectionGranularity preferred(Map<LocalDate, DayRow> rows) {
        CollectionGranularity finest = CollectionGranularity.WEEK;
        for (DayRow row : rows.values()) {
            if (row.granularity() != null) {
                finest = CollectionGranularity.finer(finest, row.granularity());
            }
        }
        return finest;
    }

    static List<Range> group(TreeSet<LocalDate> days, CollectionGranularity preferred) {
        int max = preferred == CollectionGranularity.WEEK ? WEEK_DAYS : 1;
        List<Range> ranges = new ArrayList<>();
        LocalDate from = null;
        LocalDate to = null;
        for (LocalDate day : days) {
            boolean contiguous = to != null && day.equals(to.plusDays(1));
            if (from != null && contiguous && ChronoUnit.DAYS.between(from, day) < max) {
                to = day;
                continue;
            }
            if (from != null) {
                ranges.add(new Range(from, to));
            }
            from = day;
            to = day;
        }
        if (from != null) {
            ranges.add(new Range(from, to));
        }
        return ranges;
    }

    /**
     * PES-RN-28: requests estimated for the ranges - 1 query per range plus {@code ceil(notes/25)} pages and as many
     * downloads, with the notes by the company's daily average of the last 56 days (any origin).
     *
     * @param notesLast56Days outgoing notes of the model in the last 56 days, any origin
     */
    public static int estimateRequests(List<Range> ranges, int notesLast56Days) {
        int requests = 0;
        for (Range range : ranges) {
            long notes = ceilDiv((long) notesLast56Days * range.days(), AVERAGE_BASE_DAYS);
            requests += 1 + 2 * (int) ceilDiv(notes, PAGE_SIZE);
        }
        return requests;
    }

    /**
     * PES-RN-28: today + ceil(max(0, R − left today) / daily limit). Example: R = 2,400, nothing used, limit 1,500 →
     * tomorrow. A limit of 0 gives no date (null).
     */
    public static LocalDate estimatedFinish(LocalDate today, int estimatedRequests, int leftToday, int dailyLimit) {
        if (estimatedRequests <= 0) {
            return today;
        }
        if (dailyLimit <= 0) {
            return null;
        }
        long beyondToday = Math.max(0, estimatedRequests - Math.max(0, leftToday));
        return today.plusDays(ceilDiv(beyondToday, dailyLimit));
    }

    private static long ceilDiv(long a, long b) {
        return a <= 0 ? 0 : (a + b - 1) / b;
    }
}
