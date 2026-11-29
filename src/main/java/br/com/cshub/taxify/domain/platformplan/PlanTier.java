package br.com.cshub.taxify.domain.platformplan;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.math.BigDecimal;

/** A row of platform_plan_version_tiers (CC-RN-01b) - the JPA side of {@link PlanVersionTerms.Tier}. */
@Embeddable
public class PlanTier {

    @Column(name = "from_companies", nullable = false)
    private int fromCompanies;

    @Column(name = "to_companies")
    private Integer toCompanies;

    @Column(name = "monthly_amount", precision = 15, scale = 2, nullable = false)
    private BigDecimal monthlyAmount;

    protected PlanTier() {
    }

    PlanTier(PlanVersionTerms.Tier tier) {
        this.fromCompanies = tier.fromCompanies();
        this.toCompanies = tier.toCompanies();
        this.monthlyAmount = tier.monthlyAmount();
    }

    PlanVersionTerms.Tier toTerms() {
        return new PlanVersionTerms.Tier(fromCompanies, toCompanies, monthlyAmount);
    }
}
