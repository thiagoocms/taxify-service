package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** CC-RN-01b, 01c and 01d with the (fictitious) numbers of the spec: CA-02e, CT-02, CT-03b, CT-03c, CT-03f. */
class PlanQuoteCalculatorTest {

    /** CA-02e: 1-10 R$ 100,00, 11-50 R$ 250,00, 51+ R$ 400,00, annual with 10%. */
    private static final PlanVersionTerms TIERS = new PlanVersionTerms(PlanPriceStatus.PROVISIONAL,
            PlanPricingModel.TIERED_BY_COMPANIES, null,
            List.of(new Tier(1, 10, new BigDecimal("100.00")), new Tier(11, 50, new BigDecimal("250.00")),
                    new Tier(51, null, new BigDecimal("400.00"))),
            true, new BigDecimal("10"), null, null, Set.of());

    private static PlanVersionTerms fixed(String monthly, boolean annual, String discount, Integer maxCompanies) {
        return new PlanVersionTerms(PlanPriceStatus.PROVISIONAL, PlanPricingModel.FIXED, new BigDecimal(monthly), List.of(),
                annual, discount == null ? null : new BigDecimal(discount), maxCompanies, null, Set.of());
    }

    @Test
    void ca02e37CompaniesFallIntoTheSecondTier() {
        PlanQuote quote = PlanQuoteCalculator.quote(1, TIERS, 37).orElseThrow();

        assertThat(quote.companiesCounted()).isEqualTo(37);
        assertThat(quote.tier()).isEqualTo(new Tier(11, 50, new BigDecimal("250.00")));
        assertThat(quote.monthlyAmount()).isEqualByComparingTo("250.00");
        assertThat(quote.annualGross()).isEqualByComparingTo("3000.00");
        assertThat(quote.annualDiscountPercent()).isEqualByComparingTo("10");
        assertThat(quote.annualAmount()).isEqualTo(new BigDecimal("2700.00"));
    }

    /** CT-03b: the edges of the tiers, and 0 in the first one. */
    @Test
    void ct03bTierEdges() {
        assertThat(monthly(TIERS, 10)).isEqualTo(new BigDecimal("100.00"));
        assertThat(monthly(TIERS, 11)).isEqualTo(new BigDecimal("250.00"));
        assertThat(monthly(TIERS, 50)).isEqualTo(new BigDecimal("250.00"));
        assertThat(monthly(TIERS, 51)).isEqualTo(new BigDecimal("400.00"));
        assertThat(monthly(TIERS, 100000)).isEqualTo(new BigDecimal("400.00"));
        PlanQuote zero = PlanQuoteCalculator.quote(1, TIERS, 0).orElseThrow();
        assertThat(zero.companiesCounted()).isZero();
        assertThat(zero.tier().fromCompanies()).isEqualTo(1);
        assertThat(zero.monthlyAmount()).isEqualTo(new BigDecimal("100.00"));
    }

    /** CT-02 / CC-RN-01c: 123,45 × 12 = 1.481,40 × 0,90 = 1.333,26. */
    @Test
    void ct02FixedWithTenPercent() {
        PlanQuote quote = PlanQuoteCalculator.quote(1, fixed("123.45", true, "10", 10), 3).orElseThrow();

        assertThat(quote.tier()).isNull();
        assertThat(quote.monthlyAmount()).isEqualTo(new BigDecimal("123.45"));
        assertThat(quote.annualGross()).isEqualTo(new BigDecimal("1481.40"));
        assertThat(quote.annualAmount()).isEqualTo(new BigDecimal("1333.26"));
    }

    /** CT-03c: 99,99 × 12 = 1.199,88 × 0,6667 = 799,959996 → 799,96 (HALF_UP). */
    @Test
    void ct03cRoundsOnceHalfUp() {
        PlanQuote quote = PlanQuoteCalculator.quote(1, fixed("99.99", true, "33.33", null), 1).orElseThrow();

        assertThat(quote.annualAmount()).isEqualTo(new BigDecimal("799.96"));
    }

    @Test
    void withoutDiscountOrWithoutAnnual() {
        assertThat(PlanQuoteCalculator.quote(1, fixed("50", true, null, null), 1).orElseThrow().annualAmount())
                .isEqualTo(new BigDecimal("600.00"));
        PlanQuote monthlyOnly = PlanQuoteCalculator.quote(1, fixed("50", false, "10", null), 1).orElseThrow();
        assertThat(monthlyOnly.annualAmount()).isNull();
        assertThat(monthlyOnly.annualGross()).isNull();
        assertThat(monthlyOnly.amountFor(false)).isEqualTo(new BigDecimal("50.00"));
    }

    /** CT-03f: above MAX_COMPANIES there is no quote; TO_DEFINE never has one (CA-01). */
    @Test
    void noQuoteAboveTheLimitNorToDefine() {
        assertThat(PlanQuoteCalculator.quote(1, fixed("123.45", true, "10", 100), 120)).isEmpty();
        assertThat(PlanQuoteCalculator.quote(1, fixed("123.45", true, "10", 100), 100)).isPresent();
        assertThat(PlanQuoteCalculator.quote(1, PlanVersionTerms.EMPTY, 3)).isEmpty();
        assertThat(fixed("1", false, null, 10).fitsUsage(12, 1)).isFalse();
        assertThat(new PlanVersionTerms(PlanPriceStatus.TO_DEFINE, PlanPricingModel.FIXED, null, List.of(), false, null,
                null, 2, Set.of()).fitsUsage(5, 3)).isFalse();
    }

    private static BigDecimal monthly(PlanVersionTerms terms, long companies) {
        Optional<PlanQuote> quote = PlanQuoteCalculator.quote(1, terms, companies);
        return quote.orElseThrow().monthlyAmount();
    }
}
