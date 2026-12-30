package br.com.cshub.taxify.domain.fiscaldocument;

import java.math.BigDecimal;

/**
 * The amounts of one NFS-e that the totals and the retentions read (M1), apart from the entity so the same rule serves the
 * entity and the projection of the report: ISS counts as withheld only when flagged ({@code issWithheldAmount}); IRRF,
 * CSLL and INSS are the stored value; PIS and COFINS count only when {@code pisCofinsWithheld}. A null amount is zero.
 */
public record NfseAmounts(BigDecimal serviceAmount, BigDecimal issAmount, boolean issWithheld, BigDecimal issWithheldAmount,
                          BigDecimal irrf, BigDecimal csll, BigDecimal inss, boolean pisCofinsWithheld, BigDecimal pis,
                          BigDecimal cofins) {

    public static NfseAmounts of(Nfse note) {
        return new NfseAmounts(note.getTotalAmount(), note.getIss().amount(), note.getIss().isWithheld(),
                note.getIss().withheldAmount(), note.getWithholdings().irrf(), note.getWithholdings().csll(),
                note.getWithholdings().inss(), note.isPisCofinsWithheld(), note.getPisAmount(), note.getCofinsAmount());
    }

    /** ISS retained: the withheld amount when flagged, otherwise zero. */
    public BigDecimal issRetained() {
        return issWithheld ? orZero(issWithheldAmount) : BigDecimal.ZERO;
    }

    /** PIS retained: the informed value only when the PIS/COFINS flag is true. */
    public BigDecimal pisRetained() {
        return pisCofinsWithheld ? orZero(pis) : BigDecimal.ZERO;
    }

    public BigDecimal cofinsRetained() {
        return pisCofinsWithheld ? orZero(cofins) : BigDecimal.ZERO;
    }

    /** IRRF + CSLL + INSS + PIS/COFINS when withheld. */
    public BigDecimal federalWithheld() {
        return orZero(irrf).add(orZero(csll)).add(orZero(inss)).add(pisRetained()).add(cofinsRetained());
    }

    /** ISS withheld + the federal ones. */
    public BigDecimal totalWithheld() {
        return issRetained().add(federalWithheld());
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
