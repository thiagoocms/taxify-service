package br.com.cshub.taxify.domain.reform;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

/**
 * The one IBS/CBS arithmetic of the Taxify: what the conferência ({@code IbsCbsItemCheck}, through {@code Money.tax})
 * and the Calculadora (spec 2026-11-28, CA-RN-05 and CA-RN-07) use, so the two never diverge (P-CA-06). Pure, no I/O.
 * <ul>
 *   <li>{@link #effectiveRate}: {@code rate x (100 - reduction) / 100} with 10 places {@code HALF_UP}, only when the
 *       reduction is not zero;</li>
 *   <li>{@link #tax}: {@code base x effectiveRate / 100} with 2 places {@code HALF_UP} (cents).</li>
 * </ul>
 * Rates and reductions in percent ({@code 0.9} = 0.9%).
 */
public final class IbsCbsMath {

    /** Full taxation (tributação integral). */
    public static final String FULL_CST = "000";
    /** Reduced rate (alíquota reduzida). */
    public static final String REDUCED_CST = "200";
    /** CSTs where the rate of the year applies (000 full, 200 reduced) - the others have no rate to compare or simulate. */
    public static final Set<String> TAXED_CSTS = Set.of(FULL_CST, REDUCED_CST);

    /** Places of the intermediate effective rate. */
    public static final int EFFECTIVE_RATE_SCALE = 10;
    /** Places of a tax amount (cents). */
    public static final int AMOUNT_SCALE = 2;

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private IbsCbsMath() {
    }

    /** A CST the rate of the year applies to (trimmed); null is not. */
    public static boolean isTaxedCst(String cst) {
        return cst != null && TAXED_CSTS.contains(cst.trim());
    }

    /** {@code rate x (1 - reduction%)}: the rate itself when there is no reduction, otherwise 10 places HALF_UP. */
    public static BigDecimal effectiveRate(BigDecimal ratePercent, BigDecimal reductionPercent) {
        if (reductionPercent == null || reductionPercent.signum() == 0) {
            return ratePercent;
        }
        return ratePercent.multiply(HUNDRED.subtract(reductionPercent)).divide(HUNDRED, EFFECTIVE_RATE_SCALE, RoundingMode.HALF_UP);
    }

    /** {@code base x rate% x (1 - reduction%)}, rounded to cents HALF_UP. */
    public static BigDecimal tax(BigDecimal base, BigDecimal ratePercent, BigDecimal reductionPercent) {
        return base.multiply(effectiveRate(ratePercent, reductionPercent)).divide(HUNDRED, AMOUNT_SCALE, RoundingMode.HALF_UP);
    }
}
