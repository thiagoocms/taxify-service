package br.com.cshub.taxify.service.fiscalcheck;

import br.com.cshub.taxify.domain.reform.IbsCbsMath;

import java.math.BigDecimal;

/** Small helpers the value checks share. */
final class Money {

    /** One cent - rounding item by item may leave this much. */
    static final BigDecimal TOLERANCE = new BigDecimal("0.01");

    private Money() {
    }

    /** base x rate% x (1 - reduction%), rounded to cents - the same arithmetic as the Calculadora ({@link IbsCbsMath#tax}). */
    static BigDecimal tax(BigDecimal base, BigDecimal ratePercent, BigDecimal reductionPercent) {
        return IbsCbsMath.tax(base, ratePercent, reductionPercent);
    }

    static boolean differs(BigDecimal a, BigDecimal b) {
        return a.subtract(b).abs().compareTo(TOLERANCE) > 0;
    }

    static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    static String show(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }
}
