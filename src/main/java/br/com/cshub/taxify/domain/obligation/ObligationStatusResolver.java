package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.enumerated.ObligationStatus;

import java.time.LocalDate;

/**
 * The situation of an obligation on a day (FM-RN-07), pure. The user's marking wins; without a deadline the line is
 * {@code NO_DEADLINE}; a Fronteira obligation the extract already shows as paid is {@code PAID_AT_SOURCE}; otherwise
 * {@code OVERDUE} after the deadline, {@code DUE_SOON} when at most {@code dueSoonBusinessDays} business days remain
 * (counting the deadline day itself, not today) and {@code PENDING} before that.
 */
public final class ObligationStatusResolver {

    private ObligationStatusResolver() {
    }

    /**
     * @param marking      {@code DONE} or {@code NOT_APPLICABLE} stored by the user; null = none
     * @param dueDate      the deadline; null = none
     * @param today        the day in Recife
     * @param paidAtSource the e-Fisco extract of the competence shows the amount paid
     */
    public static ObligationStatus resolve(ObligationStatus marking, LocalDate dueDate, LocalDate today, BusinessCalendar calendar,
                                           int dueSoonBusinessDays, boolean paidAtSource) {
        if (marking != null && marking.isMarking()) {
            return marking;
        }
        if (dueDate == null) {
            return ObligationStatus.NO_DEADLINE;
        }
        if (paidAtSource) {
            return ObligationStatus.PAID_AT_SOURCE;
        }
        if (today.isAfter(dueDate)) {
            return ObligationStatus.OVERDUE;
        }
        return calendar.businessDaysAfter(today, dueDate) <= dueSoonBusinessDays ? ObligationStatus.DUE_SOON : ObligationStatus.PENDING;
    }
}
