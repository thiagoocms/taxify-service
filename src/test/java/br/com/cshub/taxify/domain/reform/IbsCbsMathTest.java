package br.com.cshub.taxify.domain.reform;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** The shared IBS/CBS arithmetic (spec 2026-11-28, CA-RN-07, P-CA-06) - the same the conferência uses. */
class IbsCbsMathTest {

    @Test
    void effectiveRateIsTheRateItselfWithoutReduction() {
        assertThat(IbsCbsMath.effectiveRate(bd("0.9000"), null)).isEqualByComparingTo("0.9");
        assertThat(IbsCbsMath.effectiveRate(bd("0.9000"), BigDecimal.ZERO)).isEqualTo(bd("0.9000"));
    }

    @Test
    void effectiveRateWithReductionHasTenPlacesHalfUp() {
        // CT-CA-03: 0.9 x (1 - 60%) = 0.36; 0.1 x (1 - 40%) = 0.06
        assertThat(IbsCbsMath.effectiveRate(bd("0.9000"), bd("60"))).isEqualTo(bd("0.3600000000"));
        assertThat(IbsCbsMath.effectiveRate(bd("0.1000"), bd("40"))).isEqualTo(bd("0.0600000000"));
        // 1 x (1 - 33.3333%) = 0.666667 (10 places)
        assertThat(IbsCbsMath.effectiveRate(bd("1"), bd("33.3333"))).isEqualTo(bd("0.6666670000"));
    }

    @Test
    void taxRoundsToCentsHalfUp() {
        // CT-CA-01 and CT-CA-02
        assertThat(IbsCbsMath.tax(bd("1000.00"), bd("0.9000"), BigDecimal.ZERO)).isEqualTo(bd("9.00"));
        assertThat(IbsCbsMath.tax(bd("1234.56"), bd("0.9000"), BigDecimal.ZERO)).isEqualTo(bd("11.11"));
        assertThat(IbsCbsMath.tax(bd("1234.56"), bd("0.1000"), null)).isEqualTo(bd("1.23"));
        // CT-CA-04: 12.50 x 0.36% = 0.045 -> 0.05 (HALF_EVEN would give 0.04); 12.50 x 0.06% = 0.0075 -> 0.01
        assertThat(IbsCbsMath.tax(bd("12.50"), bd("0.9000"), bd("60"))).isEqualTo(bd("0.05"));
        assertThat(IbsCbsMath.tax(bd("12.50"), bd("0.1000"), bd("40"))).isEqualTo(bd("0.01"));
    }

    @Test
    void taxedCstsAreTheEnginesOnes() {
        assertThat(IbsCbsMath.TAXED_CSTS).containsExactlyInAnyOrder("000", "200");
        assertThat(IbsCbsMath.isTaxedCst(" 200 ")).isTrue();
        assertThat(IbsCbsMath.isTaxedCst("410")).isFalse();
        assertThat(IbsCbsMath.isTaxedCst(null)).isFalse();
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }
}
