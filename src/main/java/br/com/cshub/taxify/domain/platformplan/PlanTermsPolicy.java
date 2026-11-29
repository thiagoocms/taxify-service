package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * Pure checks of a version's terms (CC-RN-01b, CC-RN-01c), no I/O. Nothing is rounded here: an amount with more than 2
 * decimals is refused, never cut (CT-03). The first violation found is returned, in this order: status and model,
 * limits, discount, then the price (fixed amount or tiers).
 */
public final class PlanTermsPolicy {

    /** decimal(15,2): 13 integer digits. */
    static final int MAX_INTEGER_DIGITS = 13;
    static final int MONEY_PLACES = 2;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    public enum Kind {
        /** priceStatus or pricingModel missing. */
        VERSION_INVALID,
        /** A limit below 1. */
        LIMIT_INVALID,
        /** Discount outside 0-100 or with more than 2 decimals. */
        DISCOUNT_INVALID,
        /** An amount missing, not above zero, with more than 2 decimals or present where it doesn't belong. */
        PRICE_INVALID,
        /** Tiers not starting at 1, with gap or overlap, open before the last, or not ending where the limit says. */
        TIERS_INVALID
    }

    /**
     * @param field the field at fault ({@code monthlyAmount}, {@code tiers}, {@code maxCompanies}...), when one
     * @param tier  1-based position of the tier at fault (sorted by {@code fromCompanies}), when one
     */
    public record Violation(Kind kind, String field, Integer tier, Integer fromCompanies, Integer toCompanies) {

        static Violation of(Kind kind, String field) {
            return new Violation(kind, field, null, null, null);
        }

        static Violation ofTier(Kind kind, int position, Tier tier) {
            return new Violation(kind, "tiers", position, tier.fromCompanies(), tier.toCompanies());
        }
    }

    private PlanTermsPolicy() {
    }

    public static Optional<Violation> check(PlanVersionTerms terms) {
        if (terms.priceStatus() == null || terms.pricingModel() == null) {
            return Optional.of(Violation.of(Kind.VERSION_INVALID, terms.priceStatus() == null ? "priceStatus" : "pricingModel"));
        }
        if (terms.maxCompanies() != null && terms.maxCompanies() < 1) {
            return Optional.of(Violation.of(Kind.LIMIT_INVALID, "maxCompanies"));
        }
        if (terms.maxUsers() != null && terms.maxUsers() < 1) {
            return Optional.of(Violation.of(Kind.LIMIT_INVALID, "maxUsers"));
        }
        BigDecimal discount = terms.annualDiscountPercent();
        if (discount != null && (discount.signum() < 0 || discount.compareTo(HUNDRED) > 0 || places(discount) > MONEY_PLACES)) {
            return Optional.of(Violation.of(Kind.DISCOUNT_INVALID, "annualDiscountPercent"));
        }
        if (!terms.priceStatus().hasValues()) {
            return checkNoValues(terms);
        }
        return terms.tiered() ? checkTiers(terms) : checkFixed(terms);
    }

    /** TO_DEFINE: no amount at all - the showcase shows "Preço a definir". */
    private static Optional<Violation> checkNoValues(PlanVersionTerms terms) {
        if (terms.monthlyAmount() != null) {
            return Optional.of(Violation.of(Kind.PRICE_INVALID, "monthlyAmount"));
        }
        if (!terms.tiers().isEmpty()) {
            return Optional.of(Violation.of(Kind.PRICE_INVALID, "tiers"));
        }
        return Optional.empty();
    }

    private static Optional<Violation> checkFixed(PlanVersionTerms terms) {
        if (!validMoney(terms.monthlyAmount())) {
            return Optional.of(Violation.of(Kind.PRICE_INVALID, "monthlyAmount"));
        }
        if (!terms.tiers().isEmpty()) {
            return Optional.of(Violation.of(Kind.TIERS_INVALID, "tiers"));
        }
        return Optional.empty();
    }

    /**
     * CC-RN-01b: start at 1, contiguous, no overlap; only the last may be open, and only without MAX_COMPANIES - with it,
     * the last ends exactly at MAX_COMPANIES. Each amount above zero with up to 2 decimals.
     */
    private static Optional<Violation> checkTiers(PlanVersionTerms terms) {
        if (terms.monthlyAmount() != null) {
            return Optional.of(Violation.of(Kind.PRICE_INVALID, "monthlyAmount"));
        }
        List<Tier> tiers = terms.tiers();
        if (tiers.isEmpty()) {
            return Optional.of(Violation.of(Kind.TIERS_INVALID, "tiers"));
        }
        for (int i = 0; i < tiers.size(); i++) {
            Tier tier = tiers.get(i);
            int position = i + 1;
            boolean last = i == tiers.size() - 1;
            if (!validMoney(tier.monthlyAmount())) {
                return Optional.of(Violation.ofTier(Kind.PRICE_INVALID, position, tier));
            }
            boolean startsRight = i == 0 ? tier.fromCompanies() == 1
                    : tiers.get(i - 1).toCompanies() != null && tier.fromCompanies() == tiers.get(i - 1).toCompanies() + 1;
            boolean ordered = tier.toCompanies() == null || tier.toCompanies() >= tier.fromCompanies();
            boolean openOnlyAtTheEnd = last || tier.toCompanies() != null;
            if (!startsRight || !ordered || !openOnlyAtTheEnd || (last && !endsAtTheLimit(tier, terms.maxCompanies()))) {
                return Optional.of(Violation.ofTier(Kind.TIERS_INVALID, position, tier));
            }
        }
        return Optional.empty();
    }

    private static boolean endsAtTheLimit(Tier last, Integer maxCompanies) {
        return maxCompanies == null ? last.toCompanies() == null : maxCompanies.equals(last.toCompanies());
    }

    /** Above zero, up to 2 decimals (trailing zeros don't count: 10.500 is 10.50), fits decimal(15,2). */
    static boolean validMoney(BigDecimal value) {
        if (value == null || value.signum() <= 0 || places(value) > MONEY_PLACES) {
            return false;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.precision() - stripped.scale() <= MAX_INTEGER_DIGITS;
    }

    private static int places(BigDecimal value) {
        return Math.max(0, value.stripTrailingZeros().scale());
    }
}
