package br.com.cshub.taxify.domain.capture.nsu;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * NSU-RN-13: the NSU only brings documents issued from 00:00 (Recife) of the first day of the limit month on - the
 * current month of Recife minus {@code monthsBack} (1 = current + previous). Recomputed on every tick, so the limit
 * walks by itself at the turn of the month (CA-NSU-23). The same limit is used by the start-point search (NSU-RN-22),
 * the age filter (NSU-RN-23), the repositioning (NSU-RN-09) and the recovery of a new company.
 */
public record NsuReach(LocalDate limitDay, ZoneId zone) {

    public NsuReach {
        Objects.requireNonNull(limitDay, "limitDay");
        Objects.requireNonNull(zone, "zone");
        if (limitDay.getDayOfMonth() != 1) {
            throw new IllegalArgumentException("the limit is the first day of a month");
        }
    }

    public static NsuReach of(LocalDate today, int monthsBack, ZoneId zone) {
        if (monthsBack < 0) {
            throw new IllegalArgumentException("monthsBack must not be negative");
        }
        return new NsuReach(YearMonth.from(today).minusMonths(monthsBack).atDay(1), zone);
    }

    /** 00:00 of the limit day in the zone (Recife) - documents before it are too old. */
    public Instant limitInstant() {
        return limitDay.atStartOfDay(zone).toInstant();
    }

    /** NSU-RN-23: a reference instant before the limit is too old; no instant decides nothing (parse error). */
    public boolean isTooOld(Instant reference) {
        return reference != null && reference.isBefore(limitInstant());
    }

    public YearMonth limitMonth() {
        return YearMonth.from(limitDay);
    }

    /** The months of the reach, from the limit month to {@code current} (inclusive). */
    public List<YearMonth> months(YearMonth current) {
        List<YearMonth> months = new ArrayList<>();
        for (YearMonth month = limitMonth(); !month.isAfter(current); month = month.plusMonths(1)) {
            months.add(month);
        }
        return months;
    }
}
