package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanTermsPolicy.Kind;
import br.com.cshub.taxify.domain.platformplan.PlanTermsPolicy.Violation;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.enumerated.PlanFeature;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** CC-RN-01, 01b and 01c with the numbers of the spec (fictitious amounts, CT-03 and CT-03a). */
class PlanTermsPolicyTest {

    private static PlanVersionTerms fixed(String amount) {
        return new PlanVersionTerms(PlanPriceStatus.PROVISIONAL, PlanPricingModel.FIXED, amount == null ? null : new BigDecimal(amount),
                List.of(), true, new BigDecimal("10"), 10, null, Set.of(PlanFeature.SIEG_INTEGRATION));
    }

    private static PlanVersionTerms tiered(Integer maxCompanies, Tier... tiers) {
        return new PlanVersionTerms(PlanPriceStatus.FINAL, PlanPricingModel.TIERED_BY_COMPANIES, null, List.of(tiers),
                false, null, maxCompanies, null, Set.of());
    }

    private static Tier tier(int from, Integer to, String amount) {
        return new Tier(from, to, new BigDecimal(amount));
    }

    @Test
    void theFixedAmountHasUpToTwoDecimalsAndIsAboveZero() {
        assertThat(PlanTermsPolicy.check(fixed("123.45"))).isEmpty();
        assertThat(PlanTermsPolicy.check(fixed("123.450"))).as("trailing zeros are not decimals").isEmpty();
        // CT-03: 123,456 is refused, never rounded
        assertThat(PlanTermsPolicy.check(fixed("123.456"))).map(Violation::kind).contains(Kind.PRICE_INVALID);
        assertThat(PlanTermsPolicy.check(fixed("0"))).map(Violation::kind).contains(Kind.PRICE_INVALID);
        assertThat(PlanTermsPolicy.check(fixed("-1"))).map(Violation::kind).contains(Kind.PRICE_INVALID);
        assertThat(PlanTermsPolicy.check(fixed(null))).map(Violation::field).contains("monthlyAmount");
        assertThat(PlanTermsPolicy.check(fixed("99999999999999"))).as("decimal(15,2)").map(Violation::kind).contains(Kind.PRICE_INVALID);
    }

    @Test
    void toDefineHasNoValues() {
        PlanVersionTerms empty = PlanVersionTerms.EMPTY;
        assertThat(PlanTermsPolicy.check(empty)).isEmpty();
        PlanVersionTerms withAmount = new PlanVersionTerms(PlanPriceStatus.TO_DEFINE, PlanPricingModel.FIXED,
                new BigDecimal("10"), List.of(), false, null, null, null, Set.of());
        assertThat(PlanTermsPolicy.check(withAmount)).map(Violation::kind).contains(Kind.PRICE_INVALID);
    }

    /** CA-02e: 1-10, 11-50, 51+ without a company limit. */
    @Test
    void contiguousTiersFromOne() {
        assertThat(PlanTermsPolicy.check(tiered(null, tier(1, 10, "100.00"), tier(11, 50, "250.00"), tier(51, null, "400.00"))))
                .isEmpty();
        // given out of order: sorted by the start
        assertThat(PlanTermsPolicy.check(tiered(null, tier(51, null, "400"), tier(1, 10, "100"), tier(11, 50, "250")))).isEmpty();
        assertThat(PlanTermsPolicy.check(tiered(50, tier(1, 10, "100"), tier(11, 50, "250")))).isEmpty();
    }

    /** CT-03a: gap, overlap, starting at 2, last open with maxCompanies = 50. */
    @Test
    void invalidTiersSayWhichOne() {
        Optional<Violation> gap = PlanTermsPolicy.check(tiered(null, tier(1, 10, "100"), tier(12, null, "250")));
        assertThat(gap).hasValueSatisfying(v -> {
            assertThat(v.kind()).isEqualTo(Kind.TIERS_INVALID);
            assertThat(v.tier()).isEqualTo(2);
            assertThat(v.fromCompanies()).isEqualTo(12);
        });
        assertThat(PlanTermsPolicy.check(tiered(null, tier(1, 10, "100"), tier(10, null, "250"))))
                .map(Violation::tier).contains(2);
        assertThat(PlanTermsPolicy.check(tiered(null, tier(2, null, "100")))).map(Violation::tier).contains(1);
        assertThat(PlanTermsPolicy.check(tiered(50, tier(1, 10, "100"), tier(11, null, "250"))))
                .map(Violation::tier).contains(2);
        assertThat(PlanTermsPolicy.check(tiered(null, tier(1, 10, "100"), tier(11, 50, "250"))))
                .as("closed last tier without a company limit").map(Violation::tier).contains(2);
        assertThat(PlanTermsPolicy.check(tiered(null, tier(1, null, "100"), tier(11, null, "250"))))
                .as("open before the last").map(Violation::tier).contains(1);
        assertThat(PlanTermsPolicy.check(tiered(null, tier(1, 10, "100"), tier(11, 5, "250"), tier(6, null, "1"))))
                .map(Violation::kind).contains(Kind.TIERS_INVALID);
        assertThat(PlanTermsPolicy.check(tiered(null))).map(Violation::kind).contains(Kind.TIERS_INVALID);
        assertThat(PlanTermsPolicy.check(tiered(null, tier(1, null, "100.001"))))
                .hasValueSatisfying(v -> {
                    assertThat(v.kind()).isEqualTo(Kind.PRICE_INVALID);
                    assertThat(v.tier()).isEqualTo(1);
                });
    }

    @Test
    void discountAndLimits() {
        PlanVersionTerms base = fixed("99.99");
        assertThat(PlanTermsPolicy.check(withDiscount(base, "33.33"))).isEmpty();
        assertThat(PlanTermsPolicy.check(withDiscount(base, "100"))).isEmpty();
        assertThat(PlanTermsPolicy.check(withDiscount(base, "100.01"))).map(Violation::kind).contains(Kind.DISCOUNT_INVALID);
        assertThat(PlanTermsPolicy.check(withDiscount(base, "-0.01"))).map(Violation::kind).contains(Kind.DISCOUNT_INVALID);
        assertThat(PlanTermsPolicy.check(withDiscount(base, "10.555"))).map(Violation::kind).contains(Kind.DISCOUNT_INVALID);
        PlanVersionTerms zeroUsers = new PlanVersionTerms(PlanPriceStatus.TO_DEFINE, PlanPricingModel.FIXED, null, List.of(),
                false, null, null, 0, Set.of());
        assertThat(PlanTermsPolicy.check(zeroUsers)).map(Violation::field).contains("maxUsers");
        PlanVersionTerms noModel = new PlanVersionTerms(PlanPriceStatus.TO_DEFINE, null, null, List.of(), false, null, null,
                null, Set.of());
        assertThat(PlanTermsPolicy.check(noModel)).map(Violation::kind).contains(Kind.VERSION_INVALID);
    }

    /** CC-RN-01: a published or superseded version never changes - only a DRAFT is edited or published. */
    @Test
    void onlyADraftChanges() {
        UUID planId = UUID.randomUUID();
        PlatformPlanVersion v1 = PlatformPlanVersion.draft(planId, 1, PlanVersionTerms.EMPTY);
        v1.edit(fixed("123.45"));
        v1.publish("it.admin", LocalDateTime.of(2026, 12, 10, 10, 0));

        assertThat(v1.isPublished()).isTrue();
        assertThatThrownBy(() -> v1.edit(fixed("200"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> v1.publish("it.admin", LocalDateTime.now())).isInstanceOf(IllegalStateException.class);
        assertThat(v1.terms().monthlyAmount()).isEqualByComparingTo("123.45");

        PlatformPlanVersion v2 = v1.copyAsDraft(2);
        assertThat(v2.isDraft()).isTrue();
        assertThat(v2.terms()).isEqualTo(v1.terms());
        v1.supersede(LocalDateTime.of(2026, 12, 11, 10, 0));
        assertThatThrownBy(() -> v1.edit(fixed("200"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> v1.supersede(LocalDateTime.now())).isInstanceOf(IllegalStateException.class);
    }

    private static PlanVersionTerms withDiscount(PlanVersionTerms terms, String discount) {
        return new PlanVersionTerms(terms.priceStatus(), terms.pricingModel(), terms.monthlyAmount(), terms.tiers(), true,
                new BigDecimal(discount), terms.maxCompanies(), terms.maxUsers(), terms.modules());
    }
}
