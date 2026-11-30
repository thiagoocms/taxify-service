package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.enumerated.ObligationStatus;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** FM-RN-07: CT-12, CA-08 (the Recife day boundary) and the e-Fisco suggestion of CA-09. */
class ObligationStatusResolverTest {

    private static final BusinessCalendar WEEKENDS = BusinessCalendar.weekendsOnly();
    private static final LocalDate DUE = LocalDate.of(2026, 12, 21);

    private static ObligationStatus status(LocalDate today) {
        return ObligationStatusResolver.resolve(null, DUE, today, WEEKENDS, 3, false);
    }

    @Test
    void ct12_threeBusinessDaysLeftIsDueSoon_fourIsPending() {
        assertThat(status(LocalDate.of(2026, 12, 16))).isEqualTo(ObligationStatus.DUE_SOON);
        assertThat(status(LocalDate.of(2026, 12, 15))).isEqualTo(ObligationStatus.PENDING);
    }

    @Test
    void ca08_theDeadlineDayIsDueSoonUntilTheEndOfTheDayInRecife() {
        ZoneId recife = ZoneId.of("America/Recife");
        // 21/12/2026 23:59 in Recife is already 22/12 02:59 in UTC
        LocalDate lastMinute = ZonedDateTime.of(2026, 12, 21, 23, 59, 0, 0, recife).toLocalDate();
        LocalDate midnight = ZonedDateTime.of(2026, 12, 22, 0, 0, 0, 0, recife).toLocalDate();
        assertThat(status(lastMinute)).isEqualTo(ObligationStatus.DUE_SOON);
        assertThat(status(midnight)).isEqualTo(ObligationStatus.OVERDUE);
    }

    @Test
    void aMarkingWinsOverEverything() {
        assertThat(ObligationStatusResolver.resolve(ObligationStatus.DONE, DUE, DUE.plusDays(30), WEEKENDS, 3, false))
                .isEqualTo(ObligationStatus.DONE);
        assertThat(ObligationStatusResolver.resolve(ObligationStatus.NOT_APPLICABLE, null, DUE, WEEKENDS, 3, true))
                .isEqualTo(ObligationStatus.NOT_APPLICABLE);
    }

    @Test
    void noDeadlineHasItsOwnStatus() {
        assertThat(ObligationStatusResolver.resolve(null, null, DUE, WEEKENDS, 3, false)).isEqualTo(ObligationStatus.NO_DEADLINE);
    }

    @Test
    void ca09_paidAtTheSourceIsSuggestedEvenAfterTheDeadline() {
        assertThat(ObligationStatusResolver.resolve(null, DUE, DUE.plusDays(5), WEEKENDS, 3, true))
                .isEqualTo(ObligationStatus.PAID_AT_SOURCE);
    }

    @Test
    void aHolidayShortensTheCount() {
        BusinessCalendar withHoliday = BusinessCalendar.of(java.util.List.of(LocalDate.of(2026, 12, 17)));
        // 17 is a holiday: from 15/12 only 16, 18, 21 remain = 3 business days
        assertThat(ObligationStatusResolver.resolve(null, DUE, LocalDate.of(2026, 12, 15), withHoliday, 3, false))
                .isEqualTo(ObligationStatus.DUE_SOON);
    }
}
