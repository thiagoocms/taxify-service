package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * The quote of a Taxify plan (CC-RN-01b, CC-RN-01c, CC-RN-01d) - pure, {@link BigDecimal} only, no I/O. The Taxify
 * calculates; the gateway (delivery 2) only charges the amount.
 * <ul>
 *   <li>FIXED: the version's monthly amount.</li>
 *   <li>TIERED_BY_COMPANIES: the amount of the <b>whole tier</b> the count falls into (not per company); a count of 0
 *       falls into the first tier.</li>
 *   <li>Annual: {@code round(monthly × 12 × (1 − discount/100), 2, HALF_UP)} - the product is exact (the discount has
 *       at most 2 decimals), rounded once at the end.</li>
 * </ul>
 * No quote with the price TO_DEFINE, nor when the count passes MAX_COMPANIES (CT-03f).
 */
public final class PlanQuoteCalculator {

    public static final int MONEY_SCALE = 2;
    public static final RoundingMode ROUNDING = RoundingMode.HALF_UP;
    private static final BigDecimal MONTHS = BigDecimal.valueOf(12);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private PlanQuoteCalculator() {
    }

    public static Optional<PlanQuote> quote(int versionNumber, PlanVersionTerms terms, long companies) {
        if (terms.priceStatus() == null || !terms.priceStatus().hasValues()) {
            return Optional.empty();
        }
        long counted = Math.max(0, companies);
        if (!terms.allowsCompanies(counted)) {
            return Optional.empty();
        }
        Tier tier = null;
        if (terms.tiered()) {
            tier = tierFor(terms, counted).orElse(null);
            if (tier == null) {
                return Optional.empty();
            }
        }
        return priced(versionNumber, terms, counted, tier);
    }

    /** The tier a count of companies falls into (CC-RN-01b; 0 falls into the first); empty for FIXED or past the last. */
    public static Optional<Tier> tierFor(PlanVersionTerms terms, long companies) {
        if (!terms.tiered()) {
            return Optional.empty();
        }
        long lookup = Math.max(1, companies);
        return terms.tiers().stream().filter(candidate -> candidate.contains(lookup)).findFirst();
    }

    /**
     * The quote with a given tier (VP-RN-04: the tier the CS Hub chose, which may be above the count), without the
     * company limit (the assignment handles "above the limit" itself, VP-RN-10). {@code tier} null for FIXED. Empty with
     * the price TO_DEFINE.
     */
    public static Optional<PlanQuote> quoteForTier(int versionNumber, PlanVersionTerms terms, long companies, Tier tier) {
        if (terms.priceStatus() == null || !terms.priceStatus().hasValues()) {
            return Optional.empty();
        }
        if (terms.tiered() && tier == null) {
            return Optional.empty();
        }
        return priced(versionNumber, terms, Math.max(0, companies), terms.tiered() ? tier : null);
    }

    private static Optional<PlanQuote> priced(int versionNumber, PlanVersionTerms terms, long counted, Tier tier) {
        BigDecimal monthly = tier != null ? tier.monthlyAmount() : terms.monthlyAmount();
        if (monthly == null) {
            return Optional.empty();
        }
        monthly = monthly.setScale(MONEY_SCALE, ROUNDING);
        if (!terms.annualEnabled()) {
            return Optional.of(new PlanQuote(versionNumber, terms.pricingModel(), counted, tier, monthly, null, null, null));
        }
        BigDecimal discount = terms.annualDiscountPercent() == null ? BigDecimal.ZERO : terms.annualDiscountPercent();
        BigDecimal gross = monthly.multiply(MONTHS);
        BigDecimal annual = gross.multiply(HUNDRED.subtract(discount)).movePointLeft(2).setScale(MONEY_SCALE, ROUNDING);
        return Optional.of(new PlanQuote(versionNumber, terms.pricingModel(), counted, tier, monthly,
                gross.setScale(MONEY_SCALE, ROUNDING), discount, annual));
    }
}
