package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.enumerated.PlanPricingModel;

import java.math.BigDecimal;

/**
 * The quote of a plan version for a count of companies (CC-RN-01d) and its calculation memory: version, model,
 * companies counted, the tier (TIERED_BY_COMPANIES only), the monthly amount and, with the annual option, the 12 months,
 * the discount and the annual amount.
 *
 * @param tier                null for FIXED
 * @param annualGross         {@code monthly × 12}; null without the annual option
 * @param annualDiscountPercent the discount applied (0 when the version has none); null without the annual option
 * @param annualAmount        {@code round(monthly × 12 × (1 − discount/100), 2, HALF_UP)}; null without the annual option
 */
public record PlanQuote(int versionNumber,
                        PlanPricingModel pricingModel,
                        long companiesCounted,
                        Tier tier,
                        BigDecimal monthlyAmount,
                        BigDecimal annualGross,
                        BigDecimal annualDiscountPercent,
                        BigDecimal annualAmount) {

    /** The amount of a cycle: monthly, or annual (null when the version has no annual option). */
    public BigDecimal amountFor(boolean annual) {
        return annual ? annualAmount : monthlyAmount;
    }
}
