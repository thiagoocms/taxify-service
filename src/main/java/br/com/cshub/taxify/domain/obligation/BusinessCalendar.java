package br.com.cshub.taxify.domain.obligation;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.Set;

/**
 * Business days of one company (FM-RN-04, FM-RN-05): Monday to Friday except the holidays that apply to it (national,
 * its state, its city). Pure: the holidays come in already filtered for the company; an empty set means weekends only.
 */
public final class BusinessCalendar {

    private final Set<LocalDate> holidays;

    private BusinessCalendar(Set<LocalDate> holidays) {
        this.holidays = holidays;
    }

    public static BusinessCalendar weekendsOnly() {
        return new BusinessCalendar(Set.of());
    }

    public static BusinessCalendar of(Collection<LocalDate> holidays) {
        return new BusinessCalendar(Set.copyOf(holidays));
    }

    public boolean isBusinessDay(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !holidays.contains(date);
    }

    /** The date itself when it is a business day, else the first business day after it. */
    public LocalDate onOrAfter(LocalDate date) {
        LocalDate day = date;
        while (!isBusinessDay(day)) {
            day = day.plusDays(1);
        }
        return day;
    }

    /** The date itself when it is a business day, else the last business day before it. */
    public LocalDate onOrBefore(LocalDate date) {
        LocalDate day = date;
        while (!isBusinessDay(day)) {
            day = day.minusDays(1);
        }
        return day;
    }

    public LocalDate lastBusinessDayOf(YearMonth month) {
        return onOrBefore(month.atEndOfMonth());
    }

    /** Business days in {@code (from, to]}: 0 when {@code to} is not after {@code from}. */
    public int businessDaysAfter(LocalDate from, LocalDate to) {
        int count = 0;
        for (LocalDate day = from.plusDays(1); !day.isAfter(to); day = day.plusDays(1)) {
            if (isBusinessDay(day)) {
                count++;
            }
        }
        return count;
    }
}
