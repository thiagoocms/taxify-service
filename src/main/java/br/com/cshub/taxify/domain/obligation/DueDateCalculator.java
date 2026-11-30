package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.enumerated.NonBusinessDayRule;

import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.util.Optional;

/**
 * The deadline of an obligation (FM-RN-04), pure: dates only, no clock, no I/O.
 * <ol>
 *   <li>Existence: MONTHLY every month; QUARTERLY only in March, June, September and December (the competence is the
 *       last month of the quarter); ANNUAL only in {@code annualMonth}, with the reference competence being December of
 *       the previous year.</li>
 *   <li>Deadline month = reference competence + {@code dueMonthOffset}.</li>
 *   <li>FIXED_DAY: the day (the last day of the month when it is shorter), moved by the non-business-day rule;
 *       LAST_BUSINESS_DAY: the last business day of the month; FROM_SOURCE: the date the data brings, if any.</li>
 * </ol>
 */
public final class DueDateCalculator {

    private DueDateCalculator() {
    }

    /** Whether the obligation exists in the competence shown on the board. */
    public static boolean existsIn(DueTerms terms, YearMonth competence) {
        return switch (terms.periodicity()) {
            case MONTHLY -> true;
            case QUARTERLY -> competence.getMonthValue() % 3 == 0;
            case ANNUAL -> terms.annualMonth() != null && competence.getMonthValue() == terms.annualMonth();
        };
    }

    /**
     * The deadline of an obligation that {@link #existsIn exists} in the competence.
     *
     * @param sourceDate the date of the data for {@code FROM_SOURCE} (null = none)
     * @return empty when the rule is {@code FROM_SOURCE} and the data has no date
     */
    public static Optional<LocalDate> dueDate(DueTerms terms, YearMonth competence, BusinessCalendar calendar, LocalDate sourceDate) {
        YearMonth dueMonth = referenceOf(terms, competence).plusMonths(terms.dueMonthOffset());
        return switch (terms.dueRule()) {
            case FROM_SOURCE -> Optional.ofNullable(sourceDate);
            case LAST_BUSINESS_DAY -> Optional.of(calendar.lastBusinessDayOf(dueMonth));
            case FIXED_DAY -> Optional.of(adjust(dueMonth.atDay(Math.min(terms.dueDay(), dueMonth.lengthOfMonth())),
                    terms.nonBusinessDayRule(), calendar));
        };
    }

    /** The month the obligation refers to: the competence, or December of the previous year for an annual one. */
    static YearMonth referenceOf(DueTerms terms, YearMonth competence) {
        return switch (terms.periodicity()) {
            case ANNUAL -> YearMonth.of(competence.getYear() - 1, Month.DECEMBER);
            default -> competence;
        };
    }

    private static LocalDate adjust(LocalDate date, NonBusinessDayRule rule, BusinessCalendar calendar) {
        return switch (rule) {
            case NEXT -> calendar.onOrAfter(date);
            case PREVIOUS -> calendar.onOrBefore(date);
            case NONE -> date;
        };
    }
}
