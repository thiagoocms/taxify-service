package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.enumerated.PlanCycle;

import java.math.BigDecimal;

/**
 * The amounts of a plan assignment (VP-RN-04, VP-RN-05), calculated by {@link PlanAssignmentCalculator}.
 *
 * @param tier                  the contracted tier (null for FIXED)
 * @param calculatedTier        the tier of the companies in use (null for FIXED)
 * @param tierChosen            the CS Hub chose a tier above the calculated one (P-VP-01)
 * @param annualGross           {@code monthly × 12}, only on the ANNUAL cycle
 * @param annualDiscountPercent the discount applied, only on the ANNUAL cycle (0 when the version has none)
 * @param cycleAmount           MONTHLY: the monthly amount; ANNUAL: {@code round(gross × (1 − discount/100), 2, HALF_UP)}
 * @param maxCompanies          the version's limits (null = unlimited)
 */
public record PlanAssignmentQuote(PlanCycle cycle,
                                  int versionNumber,
                                  long companiesCounted,
                                  long usersCounted,
                                  Tier tier,
                                  Tier calculatedTier,
                                  boolean tierChosen,
                                  BigDecimal monthlyAmount,
                                  BigDecimal annualGross,
                                  BigDecimal annualDiscountPercent,
                                  BigDecimal cycleAmount,
                                  Integer maxCompanies,
                                  Integer maxUsers) {

    /** VP-RN-10: strictly above (equal to the limit is not above). */
    public boolean companiesOver() {
        return maxCompanies != null && companiesCounted > maxCompanies;
    }

    public boolean usersOver() {
        return maxUsers != null && usersCounted > maxUsers;
    }

    public boolean overLimit() {
        return companiesOver() || usersOver();
    }
}
