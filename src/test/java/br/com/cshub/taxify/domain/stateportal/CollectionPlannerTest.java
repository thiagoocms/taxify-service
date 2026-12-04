package br.com.cshub.taxify.domain.stateportal;

import br.com.cshub.taxify.enumerated.CollectionDayStatus;
import br.com.cshub.taxify.enumerated.CollectionGranularity;
import br.com.cshub.taxify.enumerated.CollectionRunType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Spec 2026-12-04: the cursor per company × model × day (PES-RN-21), the granularity (PES-RN-20a) and PES-RN-28. */
class CollectionPlannerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);

    @Test
    void ct14TheRoutineRereadsTheLastTwoDaysAndNeverToday() {
        Map<LocalDate, CollectionPlanner.DayRow> rows = done(TODAY.minusDays(56), TODAY.minusDays(1), CollectionGranularity.WEEK);

        CollectionPlanner.Plan plan = CollectionPlanner.plan(rows, TODAY, 56, 2, CollectionRunType.MAIN);

        assertThat(plan.pendingDays()).isZero();
        assertThat(plan.ranges()).containsExactly(new CollectionPlanner.Range(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 4)));
    }

    @Test
    void theInitialLoadGroupsThePendingDaysInWeeks() {
        CollectionPlanner.Plan plan = CollectionPlanner.plan(Map.of(), TODAY, 56, 2, CollectionRunType.MAIN);

        assertThat(plan.pendingDays()).isEqualTo(56);
        assertThat(plan.ranges()).hasSize(8).allMatch(range -> range.days() == 7);
        assertThat(plan.ranges().getFirst().from()).isEqualTo(LocalDate.of(2026, 10, 10));
        assertThat(plan.ranges().getLast().to()).isEqualTo(LocalDate.of(2026, 12, 4));
    }

    @Test
    void ct17bACompanyThatWentDownToTheDayIsPlannedDayByDay() {
        Map<LocalDate, CollectionPlanner.DayRow> rows = done(TODAY.minusDays(56), TODAY.minusDays(4), CollectionGranularity.DAY);
        rows.put(TODAY.minusDays(10), new CollectionPlanner.DayRow(CollectionDayStatus.TOO_MANY_RESULTS, CollectionGranularity.DAY));

        CollectionPlanner.Plan plan = CollectionPlanner.plan(rows, TODAY, 56, 2, CollectionRunType.MAIN);

        assertThat(plan.preferred()).isEqualTo(CollectionGranularity.DAY);
        assertThat(plan.pendingDays()).isEqualTo(3);
        assertThat(plan.ranges()).hasSize(3).allMatch(range -> range.days() == 1);
    }

    @Test
    void aTooManyResultsDayIsNotReread() {
        Map<LocalDate, CollectionPlanner.DayRow> rows = done(TODAY.minusDays(56), TODAY.minusDays(1), CollectionGranularity.WEEK);
        rows.put(TODAY.minusDays(2), new CollectionPlanner.DayRow(CollectionDayStatus.TOO_MANY_RESULTS, CollectionGranularity.HALF_DAY));

        CollectionPlanner.Plan plan = CollectionPlanner.plan(rows, TODAY, 56, 2, CollectionRunType.MAIN);

        assertThat(plan.ranges()).containsExactly(new CollectionPlanner.Range(TODAY.minusDays(3), TODAY.minusDays(3)),
                new CollectionPlanner.Range(TODAY.minusDays(1), TODAY.minusDays(1)));
    }

    @Test
    void ct17dTheSmallerRoundOnlyLooksAtToday() {
        CollectionPlanner.Plan plan = CollectionPlanner.plan(Map.of(), TODAY, 56, 2, CollectionRunType.INTRADAY);

        assertThat(plan.ranges()).containsExactly(new CollectionPlanner.Range(TODAY, TODAY));
        assertThat(plan.pendingDays()).as("still reported for the panel").isEqualTo(56);
    }

    @Test
    void theEstimateIsOneQueryPerRangePlusPagesAndDownloads() {
        // 560 notes in 56 days = 10 a day; one week = 70 notes = 3 pages -> 1 + 2 x 3 = 7
        assertThat(CollectionPlanner.estimateRequests(List.of(new CollectionPlanner.Range(TODAY.minusDays(7), TODAY.minusDays(1))),
                560)).isEqualTo(7);
        // a company without notes costs only the query
        assertThat(CollectionPlanner.estimateRequests(List.of(new CollectionPlanner.Range(TODAY, TODAY)), 0)).isEqualTo(1);
    }

    @Test
    void pes28TheForecastOfTheExample() {
        // R = 2,400, nothing used today, 1,500 a day -> tomorrow
        assertThat(CollectionPlanner.estimatedFinish(TODAY, 2400, 1500, 1500)).isEqualTo(TODAY.plusDays(1));
        // with the default daily limit of 3,000 the load fits today
        assertThat(CollectionPlanner.estimatedFinish(TODAY, 2400, 3000, 3000)).isEqualTo(TODAY);
        assertThat(CollectionPlanner.estimatedFinish(TODAY, 2400, 0, 1500)).isEqualTo(TODAY.plusDays(2));
        assertThat(CollectionPlanner.estimatedFinish(TODAY, 0, 0, 1500)).isEqualTo(TODAY);
        assertThat(CollectionPlanner.estimatedFinish(TODAY, 10, 0, 0)).isNull();
    }

    @Test
    void pes21AModelWithoutHistoryIsSearchedWeeklyNeverDaily() {
        // never searched: the whole window, by week
        CollectionPlanner.Plan first = CollectionPlanner.discovery(Map.of(), TODAY, 56, CollectionRunType.MAIN);
        assertThat(first.ranges()).hasSize(8).allMatch(range -> range.days() == 7);
        assertThat(first.preferred()).isEqualTo(CollectionGranularity.WEEK);

        // searched until 3 days ago (nothing found): waits for a week to pile up, no daily re-reading
        Map<LocalDate, CollectionPlanner.DayRow> rows = done(TODAY.minusDays(56), TODAY.minusDays(4), CollectionGranularity.WEEK);
        assertThat(CollectionPlanner.discovery(rows, TODAY, 56, CollectionRunType.MAIN).empty()).isTrue();

        // a week piled up: one weekly query
        Map<LocalDate, CollectionPlanner.DayRow> week = done(TODAY.minusDays(56), TODAY.minusDays(8), CollectionGranularity.WEEK);
        assertThat(CollectionPlanner.discovery(week, TODAY, 56, CollectionRunType.MAIN).ranges())
                .containsExactly(new CollectionPlanner.Range(TODAY.minusDays(7), TODAY.minusDays(1)));
        // never in the smaller round
        assertThat(CollectionPlanner.discovery(Map.of(), TODAY, 56, CollectionRunType.INTRADAY).empty()).isTrue();
    }

    private static Map<LocalDate, CollectionPlanner.DayRow> done(LocalDate from, LocalDate to, CollectionGranularity granularity) {
        Map<LocalDate, CollectionPlanner.DayRow> rows = new HashMap<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            rows.put(day, new CollectionPlanner.DayRow(CollectionDayStatus.DONE, granularity));
        }
        return rows;
    }
}
