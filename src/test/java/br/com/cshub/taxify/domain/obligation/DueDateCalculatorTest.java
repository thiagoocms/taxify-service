package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.enumerated.DueRule;
import br.com.cshub.taxify.enumerated.NonBusinessDayRule;
import br.com.cshub.taxify.enumerated.Periodicity;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** FM-RN-04 and FM-RN-05, with the numbers of the spec (CT-01 to CT-11, CA-05 to CA-07). Holidays are fictitious test data. */
class DueDateCalculatorTest {

    private static final BusinessCalendar WEEKENDS = BusinessCalendar.weekendsOnly();

    private static DueTerms fixed(int day, int offset, NonBusinessDayRule rule) {
        return new DueTerms(Periodicity.MONTHLY, null, DueRule.FIXED_DAY, day, offset, rule);
    }

    private static LocalDate due(DueTerms terms, String competence, BusinessCalendar calendar) {
        return DueDateCalculator.dueDate(terms, YearMonth.parse(competence), calendar, null).orElseThrow();
    }

    @Test
    void ct01_day20NextMonthMovesTheSundayToTheMonday() {
        assertThat(due(fixed(20, 1, NonBusinessDayRule.NEXT), "2026-11", WEEKENDS)).isEqualTo(LocalDate.of(2026, 12, 21));
    }

    @Test
    void ct02_samePreviousMovesTheSundayBackToTheFriday_likeTheRetentionDarf() {
        assertThat(due(fixed(20, 1, NonBusinessDayRule.PREVIOUS), "2026-11", WEEKENDS)).isEqualTo(LocalDate.of(2026, 12, 18));
    }

    @Test
    void ct03_day28OnAMondayStays() {
        assertThat(due(fixed(28, 1, NonBusinessDayRule.NEXT), "2026-11", WEEKENDS)).isEqualTo(LocalDate.of(2026, 12, 28));
    }

    @Test
    void ct04_day28OfFebruaryOnASundayGoesToMarch() {
        assertThat(due(fixed(28, 1, NonBusinessDayRule.NEXT), "2027-01", WEEKENDS)).isEqualTo(LocalDate.of(2027, 3, 1));
    }

    @Test
    void ct05_day31InAShortMonthIsTheLastDayThenMoved() {
        assertThat(due(fixed(31, 1, NonBusinessDayRule.NEXT), "2027-01", WEEKENDS)).isEqualTo(LocalDate.of(2027, 3, 1));
    }

    @Test
    void noneKeepsTheWeekendDate() {
        assertThat(due(fixed(20, 1, NonBusinessDayRule.NONE), "2026-11", WEEKENDS)).isEqualTo(LocalDate.of(2026, 12, 20));
    }

    @Test
    void ct06_lastBusinessDayCrossesTheYear() {
        DueTerms terms = new DueTerms(Periodicity.MONTHLY, null, DueRule.LAST_BUSINESS_DAY, null, 1, NonBusinessDayRule.NONE);
        assertThat(due(terms, "2026-12", WEEKENDS)).isEqualTo(LocalDate.of(2027, 1, 29));
    }

    @Test
    void ct07_quarterlyOnlyExistsAtTheEndOfTheQuarter() {
        DueTerms terms = new DueTerms(Periodicity.QUARTERLY, null, DueRule.LAST_BUSINESS_DAY, null, 1, NonBusinessDayRule.NONE);
        assertThat(DueDateCalculator.existsIn(terms, YearMonth.parse("2026-11"))).isFalse();
        assertThat(List.of("2026-03", "2026-06", "2026-09", "2026-12"))
                .allSatisfy(month -> assertThat(DueDateCalculator.existsIn(terms, YearMonth.parse(month))).isTrue());
    }

    @Test
    void ct08_quarterlyLastBusinessDay() {
        DueTerms terms = new DueTerms(Periodicity.QUARTERLY, null, DueRule.LAST_BUSINESS_DAY, null, 1, NonBusinessDayRule.NONE);
        assertThat(due(terms, "2026-12", WEEKENDS)).isEqualTo(LocalDate.of(2027, 1, 29));
    }

    @Test
    void annualExistsOnlyInItsMonthAndCountsFromDecemberOfThePreviousYear() {
        DueTerms terms = new DueTerms(Periodicity.ANNUAL, 3, DueRule.LAST_BUSINESS_DAY, null, 3, NonBusinessDayRule.NONE);
        assertThat(DueDateCalculator.existsIn(terms, YearMonth.parse("2027-03"))).isTrue();
        assertThat(DueDateCalculator.existsIn(terms, YearMonth.parse("2027-04"))).isFalse();
        // reference = 2026-12, + 3 months = March 2027; its last business day is Wednesday 31
        assertThat(due(terms, "2027-03", WEEKENDS)).isEqualTo(LocalDate.of(2027, 3, 31));
    }

    @Test
    void ct09_fromSourceTakesTheDateOfTheDataAndHasNoneWithoutIt() {
        DueTerms terms = new DueTerms(Periodicity.MONTHLY, null, DueRule.FROM_SOURCE, null, 1, NonBusinessDayRule.NONE);
        assertThat(DueDateCalculator.dueDate(terms, YearMonth.parse("2026-11"), WEEKENDS, LocalDate.of(2026, 12, 28)))
                .contains(LocalDate.of(2026, 12, 28));
        assertThat(DueDateCalculator.dueDate(terms, YearMonth.parse("2026-11"), WEEKENDS, null)).isEmpty();
    }

    @Test
    void ct11_ca07_aHolidayPushesTheDeadlineToTheNextBusinessDay() {
        BusinessCalendar withHoliday = BusinessCalendar.of(List.of(LocalDate.of(2026, 12, 21)));
        assertThat(due(fixed(20, 1, NonBusinessDayRule.NEXT), "2026-11", withHoliday)).isEqualTo(LocalDate.of(2026, 12, 22));
    }

    @Test
    void ct10_aHolidayOfAnotherPlaceNeverReachesTheCalendar_soTheDeadlineStays() {
        // the calendar of a company outside the city is built without the city holiday (CalendarHoliday#appliesTo)
        assertThat(due(fixed(20, 1, NonBusinessDayRule.NEXT), "2026-11", BusinessCalendar.of(List.of()))).isEqualTo(LocalDate.of(2026, 12, 21));
    }

    @Test
    void aHolidayAlsoMovesTheLastBusinessDayBack() {
        BusinessCalendar withHoliday = BusinessCalendar.of(List.of(LocalDate.of(2027, 1, 29)));
        DueTerms terms = new DueTerms(Periodicity.MONTHLY, null, DueRule.LAST_BUSINESS_DAY, null, 1, NonBusinessDayRule.NONE);
        assertThat(due(terms, "2026-12", withHoliday)).isEqualTo(LocalDate.of(2027, 1, 28));
    }

    @Test
    void previousRuleSkipsAHolidayBeforeTheWeekend() {
        BusinessCalendar withHoliday = BusinessCalendar.of(List.of(LocalDate.of(2026, 12, 18)));
        assertThat(due(fixed(20, 1, NonBusinessDayRule.PREVIOUS), "2026-11", withHoliday)).isEqualTo(LocalDate.of(2026, 12, 17));
    }
}
