package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.enumerated.PlanFeature;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Everything of a plan version that goes to the contract (CC-RN-01, 01a, 01b, 01c): price status and model, the fixed
 * monthly amount or the tiers, the annual option and its discount, the limits (null = unlimited) and the modules.
 * Immutable; the tiers come sorted by {@code fromCompanies}.
 */
public record PlanVersionTerms(PlanPriceStatus priceStatus,
                               PlanPricingModel pricingModel,
                               BigDecimal monthlyAmount,
                               List<Tier> tiers,
                               boolean annualEnabled,
                               BigDecimal annualDiscountPercent,
                               Integer maxCompanies,
                               Integer maxUsers,
                               Set<PlanFeature> modules) {

    /** The empty draft: price to define, fixed model, no annual, no limits, no modules. */
    public static final PlanVersionTerms EMPTY = new PlanVersionTerms(PlanPriceStatus.TO_DEFINE, PlanPricingModel.FIXED,
            null, List.of(), false, null, null, null, Set.of());

    /**
     * A tier of TIERED_BY_COMPANIES (CC-RN-01b): the amount of the whole tier, not per company.
     *
     * @param toCompanies null = no ceiling (the last tier only)
     */
    public record Tier(int fromCompanies, Integer toCompanies, BigDecimal monthlyAmount) {

        public boolean contains(long companies) {
            return companies >= fromCompanies && (toCompanies == null || companies <= toCompanies);
        }
    }

    public PlanVersionTerms {
        tiers = tiers == null ? List.of() : tiers.stream().sorted(Comparator.comparingInt(Tier::fromCompanies)).toList();
        modules = modules == null || modules.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(modules));
    }

    public boolean tiered() {
        return pricingModel == PlanPricingModel.TIERED_BY_COMPANIES;
    }

    /** The number of companies the plan allows: null = unlimited. */
    public boolean allowsCompanies(long companies) {
        return maxCompanies == null || companies <= maxCompanies;
    }

    /** CC-RN-03: "Cabe no seu uso" - companies and users within the limits. */
    public boolean fitsUsage(long companies, long users) {
        return allowsCompanies(companies) && (maxUsers == null || users <= maxUsers);
    }
}
