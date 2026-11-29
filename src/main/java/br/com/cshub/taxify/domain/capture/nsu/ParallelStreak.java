package br.com.cshub.taxify.domain.capture.nsu;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * N2-RN-08, pure: the days in a row the criterion passed up to the last one. A {@code FAILED} day resets it, a
 * {@code SKIPPED} or {@code QUEUED} day (and a day with no run) neither adds nor resets. Only days from {@code since}
 * on count (the day the NSU was turned on, or the last return to the parallel, N2-RN-03). {@code ready} needs the
 * required days and a streak that crosses a month turn (P-N2-11).
 */
public record ParallelStreak(int days, boolean crossesMonthTurn) {

    /** One day of the criterion. */
    public record Day(LocalDate date, ParallelCheck.Result result) {
    }

    public static ParallelStreak of(Collection<Day> days, LocalDate since) {
        List<Day> ordered = days.stream().filter(day -> since == null || !day.date().isBefore(since))
                .sorted(Comparator.comparing(Day::date)).toList();
        int streak = 0;
        Set<YearMonth> months = new HashSet<>();
        for (Day day : ordered) {
            if (day.result() == ParallelCheck.Result.PASSED) {
                streak++;
                months.add(YearMonth.from(day.date()));
            } else if (day.result() == ParallelCheck.Result.FAILED) {
                streak = 0;
                months.clear();
            }
        }
        return new ParallelStreak(streak, months.size() >= 2);
    }

    public boolean ready(int requiredDays) {
        return days >= requiredDays && crossesMonthTurn;
    }
}
