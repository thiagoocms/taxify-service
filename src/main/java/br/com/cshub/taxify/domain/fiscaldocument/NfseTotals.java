package br.com.cshub.taxify.domain.fiscaldocument;

import java.math.BigDecimal;

/**
 * The exact sums of a set of NFS-e (no rounding between additions) - the cards of the NFS-e screen and the report read the
 * same numbers from here. Immutable: {@link #plus} gives the next total.
 */
public record NfseTotals(long count, BigDecimal serviceAmount, BigDecimal issAmount, BigDecimal issWithheld, BigDecimal irrf,
                         BigDecimal pis, BigDecimal cofins, BigDecimal csll, BigDecimal inss, BigDecimal federalWithheld,
                         BigDecimal totalWithheld) {

    public static final NfseTotals EMPTY = new NfseTotals(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
            BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

    public NfseTotals plus(NfseAmounts note) {
        BigDecimal federal = note.federalWithheld();
        BigDecimal issRetained = note.issRetained();
        return new NfseTotals(count + 1, serviceAmount.add(orZero(note.serviceAmount())),
                issAmount.add(orZero(note.issAmount())), issWithheld.add(issRetained), irrf.add(orZero(note.irrf())),
                pis.add(note.pisRetained()), cofins.add(note.cofinsRetained()), csll.add(orZero(note.csll())),
                inss.add(orZero(note.inss())), federalWithheld.add(federal), totalWithheld.add(issRetained.add(federal)));
    }

    /** Column by column, as the "Total geral" of the report. */
    public NfseTotals plus(NfseTotals other) {
        return new NfseTotals(count + other.count, serviceAmount.add(other.serviceAmount), issAmount.add(other.issAmount),
                issWithheld.add(other.issWithheld), irrf.add(other.irrf), pis.add(other.pis), cofins.add(other.cofins),
                csll.add(other.csll), inss.add(other.inss), federalWithheld.add(other.federalWithheld),
                totalWithheld.add(other.totalWithheld));
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
