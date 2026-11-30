package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.enumerated.DueRule;
import br.com.cshub.taxify.enumerated.NonBusinessDayRule;
import br.com.cshub.taxify.enumerated.Periodicity;

/**
 * The deadline rule of an obligation as the catalog states it (FM-RN-04): all of it is data, with its source in the
 * catalog entry - the code carries no deadline.
 *
 * @param annualMonth    month (1-12) in which an {@link Periodicity#ANNUAL} obligation is on the board
 * @param dueDay         day of the month for {@link DueRule#FIXED_DAY}
 * @param dueMonthOffset months after the reference competence (1 = the next month)
 */
public record DueTerms(Periodicity periodicity, Integer annualMonth, DueRule dueRule, Integer dueDay, int dueMonthOffset,
                       NonBusinessDayRule nonBusinessDayRule) {
}
