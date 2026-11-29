package br.com.cshub.taxify.domain.capture.nsu;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The exit criterion of the parallel (N2-RN-04 to 08) with the numbers of the spec (CT-N2-02, 07, 08, 09, 35, 37). */
class ParallelCriteriaRulesTest {

    private static final UUID E1 = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
    private static final UUID E2 = UUID.fromString("00000000-0000-0000-0000-0000000000e2");
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    /** 01/12/2026 06:30 Recife. */
    private static final LocalDateTime RUN_DEC_01 = LocalDateTime.of(2026, 12, 1, 6, 30);
    /** 20/11/2026 06:30 Recife. */
    private static final LocalDateTime RUN_NOV_20 = LocalDateTime.of(2026, 11, 20, 6, 30);

    // ------------------------------------------------------------------ N2-RN-08 streak

    private static List<ParallelStreak.Day> passedFrom(LocalDate from, LocalDate to) {
        List<ParallelStreak.Day> days = new ArrayList<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            days.add(new ParallelStreak.Day(day, ParallelCheck.Result.PASSED));
        }
        return days;
    }

    @Test
    void ctN202TheStreakRestartsAfterAFailedDayAndNeedsAMonthTurn() {
        List<ParallelStreak.Day> december = new ArrayList<>(passedFrom(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 30)));
        december.set(14, new ParallelStreak.Day(LocalDate.of(2026, 12, 15), ParallelCheck.Result.FAILED));
        ParallelStreak on30 = ParallelStreak.of(december, LocalDate.of(2026, 11, 28));
        assertThat(on30.days()).isEqualTo(15);
        assertThat(on30.crossesMonthTurn()).isFalse();
        assertThat(on30.ready(30)).isFalse();

        List<ParallelStreak.Day> untilJanuary = new ArrayList<>(december);
        untilJanuary.addAll(passedFrom(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 14)));
        ParallelStreak on14 = ParallelStreak.of(untilJanuary, LocalDate.of(2026, 11, 28));
        assertThat(on14.days()).isEqualTo(30); // 16/12 to 31/12 = 16 + 01/01 to 14/01 = 14
        assertThat(on14.crossesMonthTurn()).isTrue();
        assertThat(on14.ready(30)).isTrue();
    }

    @Test
    void ctN209ASkippedDayNeitherAddsNorResets() {
        List<ParallelStreak.Day> days = new ArrayList<>(passedFrom(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3)));
        days.add(new ParallelStreak.Day(LocalDate.of(2026, 12, 4), ParallelCheck.Result.SKIPPED));
        days.add(new ParallelStreak.Day(LocalDate.of(2026, 12, 5), ParallelCheck.Result.QUEUED));
        days.addAll(passedFrom(LocalDate.of(2026, 12, 6), LocalDate.of(2026, 12, 7)));
        assertThat(ParallelStreak.of(days, null).days()).isEqualTo(5);
    }

    @Test
    void onlyTheDaysSinceTheReturnToTheParallelCount() {
        List<ParallelStreak.Day> days = passedFrom(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10));
        assertThat(ParallelStreak.of(days, LocalDate.of(2026, 12, 6)).days()).isEqualTo(5);
    }

    // ------------------------------------------------------------------ N2-RN-05 and 06, C2

    private static ParallelCountCheck.Count count(UUID company, String type, String side, int total, Integer gap, LocalDateTime at) {
        return new ParallelCountCheck.Count(company, type, side, NOV, total, gap, at);
    }

    private static ParallelCountCheck.DeliveredKey key(UUID company, String type, String side) {
        return new ParallelCountCheck.DeliveredKey(company, type, side, NOV);
    }

    @Test
    void ctN207TheShortfallIsTheCountMinusTheKnownGapMinusTheNsu() {
        LocalDateTime recent = RUN_NOV_20.minusHours(2);
        List<ParallelCountCheck.Count> counts = List.of(count(E1, "NFE", "RECEIVED", 40, 2, recent),
                count(E1, "NFE", "ISSUED", 12, 0, recent));
        ParallelCountCheck.Shortfall shortfall = ParallelCountCheck.evaluate(List.of(E1), List.of(NOV), counts,
                Map.of(key(E1, "NFE", "RECEIVED"), 37, key(E1, "NFE", "ISSUED"), 12), RUN_NOV_20);
        assertThat(shortfall.nfe()).isEqualTo(1);
        assertThat(shortfall.total()).isEqualTo(1);
        assertThat(shortfall.countsMissing()).isZero();

        ParallelCountCheck.Shortfall none = ParallelCountCheck.evaluate(List.of(E1), List.of(NOV), counts,
                Map.of(key(E1, "NFE", "RECEIVED"), 38, key(E1, "NFE", "ISSUED"), 12), RUN_NOV_20);
        assertThat(none.total()).isZero();
    }

    @Test
    void ctN208ACompanyWithoutARecentCountIsNoDataNotAFailure() {
        LocalDateTime threeDaysAgo = RUN_NOV_20.minusDays(3);
        ParallelCountCheck.Shortfall shortfall = ParallelCountCheck.evaluate(List.of(E2), List.of(NOV),
                List.of(count(E2, "NFE", "RECEIVED", 50, 0, threeDaysAgo), count(E2, "NFE", "ISSUED", 50, 0, threeDaysAgo)),
                Map.of(), RUN_NOV_20);
        assertThat(shortfall.countsMissing()).isEqualTo(1);
        assertThat(shortfall.total()).isZero();
    }

    @Test
    void ctN235AClosedMonthUsesTheLastCountTakenAfterItEnded() {
        LocalDateTime afterTheEnd = LocalDateTime.of(2026, 12, 1, 0, 5);
        LocalDateTime beforeTheEnd = LocalDateTime.of(2026, 11, 30, 23, 59);
        ParallelCountCheck.Count closed = count(E1, "NFE", "RECEIVED", 10, 0, afterTheEnd);
        assertThat(ParallelCountCheck.isRecent(closed, YearMonth.of(2026, 12), RUN_DEC_01)).isTrue();
        assertThat(ParallelCountCheck.isRecent(count(E1, "NFE", "RECEIVED", 10, 0, beforeTheEnd), YearMonth.of(2026, 12),
                RUN_DEC_01)).isFalse();
        // the current month: only the last 24 h
        ParallelCountCheck.Count current = new ParallelCountCheck.Count(E1, "NFE", "RECEIVED", YearMonth.of(2026, 12), 1, 0,
                RUN_DEC_01.minusHours(25));
        assertThat(ParallelCountCheck.isRecent(current, YearMonth.of(2026, 12), RUN_DEC_01)).isFalse();
    }

    @Test
    void ctN237TheCteCountIsInformativeAndTheNfceCountsWhenThere() {
        LocalDateTime recent = RUN_NOV_20.minusHours(1);
        ParallelCountCheck.Shortfall shortfall = ParallelCountCheck.evaluate(List.of(E2), List.of(NOV),
                List.of(count(E2, "NFE", "RECEIVED", 0, null, recent), count(E2, "NFE", "ISSUED", 0, null, recent),
                        count(E2, "CTE", "RECEIVED", 30, null, recent), count(E2, "NFCE", "ISSUED", 12, null, recent)),
                Map.of(key(E2, "CTE", "RECEIVED"), 28, key(E2, "NFCE", "ISSUED"), 12), RUN_NOV_20);
        assertThat(shortfall.cteDiff()).isEqualTo(2);
        assertThat(shortfall.nfce()).isZero();
        assertThat(shortfall.total()).as("the CT-e never fails the day").isZero();
    }

    // ------------------------------------------------------------------ N2-RN-04 to 08, the day

    private static ParallelCheck.Facts healthy(int onlyPeriodNfse, int events, int maxFailures, int ticks, int upToDate) {
        return new ParallelCheck.Facts(0, 0, onlyPeriodNfse, ParallelCountCheck.Shortfall.NONE, events, true, false, false,
                maxFailures, 0, ticks, upToDate, false, false);
    }

    @Test
    void aHealthyDayPasses() {
        ParallelCheck.Outcome outcome = ParallelCheck.evaluate(healthy(0, 0, 3, 288, 280));
        assertThat(outcome.result()).isEqualTo(ParallelCheck.Result.PASSED);
        assertThat(outcome.upToDateRatio()).isEqualByComparingTo(new BigDecimal("0.9722"));
        assertThat(outcome.upToDateRatio().scale()).isEqualTo(4);
        assertThat(outcome.failingChecks()).isEmpty();
    }

    @Test
    void caN205AnNfseOnlyInThePeriodFailsC1() {
        ParallelCheck.Outcome outcome = ParallelCheck.evaluate(healthy(1, 0, 0, 288, 288));
        assertThat(outcome.result()).isEqualTo(ParallelCheck.Result.FAILED);
        assertThat(outcome.onlyPeriod()).isEqualTo(1);
        assertThat(outcome.failingChecks()).containsExactly("C1");
    }

    @Test
    void ctN210AnOldEventOfThePeriodFailsC3AndTwelveFailuresInARowFailC4() {
        assertThat(ParallelCheck.evaluate(healthy(0, 1, 0, 288, 288)).failingChecks()).containsExactly("C3");
        assertThat(ParallelCheck.evaluate(healthy(0, 0, 11, 288, 288)).result()).isEqualTo(ParallelCheck.Result.PASSED);
        assertThat(ParallelCheck.evaluate(healthy(0, 0, 12, 288, 288)).failingChecks()).containsExactly("C4");
    }

    @Test
    void lessThan95PercentUpToDateFailsC5ExceptOnAFirstLoadDay() {
        assertThat(ParallelCheck.evaluate(healthy(0, 0, 0, 100, 94)).failingChecks()).containsExactly("C5");
        assertThat(ParallelCheck.evaluate(healthy(0, 0, 0, 100, 95)).result()).isEqualTo(ParallelCheck.Result.PASSED);
        ParallelCheck.Facts firstLoadDay = new ParallelCheck.Facts(0, 0, 0, ParallelCountCheck.Shortfall.NONE, 0, true, false,
                false, 0, 0, 100, 10, true, false);
        assertThat(ParallelCheck.evaluate(firstLoadDay).result()).isEqualTo(ParallelCheck.Result.PASSED);
    }

    @Test
    void ctN209ABlockedFirmOrADayWithoutTicksIsSkipped() {
        ParallelCheck.Facts blocked = new ParallelCheck.Facts(5, 0, 0, ParallelCountCheck.Shortfall.NONE, 0, true, false, false,
                0, 0, 288, 288, false, true);
        assertThat(ParallelCheck.evaluate(blocked).result()).isEqualTo(ParallelCheck.Result.SKIPPED);
        assertThat(ParallelCheck.evaluate(healthy(3, 0, 0, 0, 0)).result()).isEqualTo(ParallelCheck.Result.SKIPPED);
    }

    @Test
    void anUnhealthyStreamFailsC4() {
        ParallelCheck.Facts noFirstLoad = new ParallelCheck.Facts(0, 0, 0, ParallelCountCheck.Shortfall.NONE, 0, false, false,
                false, 0, 0, 288, 288, true, false);
        ParallelCheck.Facts gap = new ParallelCheck.Facts(0, 0, 0, ParallelCountCheck.Shortfall.NONE, 0, true, true, false, 0, 0,
                288, 288, false, false);
        ParallelCheck.Facts shortfall = new ParallelCheck.Facts(0, 0, 0, new ParallelCountCheck.Shortfall(1, 0, 0, 0), 0, true,
                false, false, 0, 0, 288, 288, false, false);
        assertThat(ParallelCheck.evaluate(noFirstLoad).failingChecks()).containsExactly("C4");
        assertThat(ParallelCheck.evaluate(gap).failingChecks()).containsExactly("C4");
        assertThat(ParallelCheck.evaluate(shortfall).failingChecks()).containsExactly("C2");
    }
}
