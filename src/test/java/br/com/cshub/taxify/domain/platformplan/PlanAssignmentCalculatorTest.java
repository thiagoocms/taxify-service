package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.enumerated.PlanAssignmentDirection;
import br.com.cshub.taxify.enumerated.PlanAssignmentKind;
import br.com.cshub.taxify.enumerated.PlanCycle;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * VP-RN-03 to VP-RN-07 with the fictitious plans of the spec (section 11): CT-VP-01 to CT-VP-09 and CT-VP-11 to 13.
 * "Fixo Teste" R$ 123,45 (max 10 companies, 2 users, annual 10%); "Fixo Maior" R$ 234,56 (30 / 5, annual 10%);
 * "Faixa Teste" 1-50 R$ 100,00, 51-100 R$ 180,00, 101-200 R$ 300,00 (max 200 / 10, annual 15%).
 */
class PlanAssignmentCalculatorTest {

    static final PlanVersionTerms FIXO_TESTE = fixed("123.45", 10, 2);
    static final PlanVersionTerms FIXO_MAIOR = fixed("234.56", 30, 5);
    static final PlanVersionTerms FAIXA_TESTE = new PlanVersionTerms(PlanPriceStatus.PROVISIONAL,
            PlanPricingModel.TIERED_BY_COMPANIES, null,
            List.of(new Tier(1, 50, new BigDecimal("100.00")), new Tier(51, 100, new BigDecimal("180.00")),
                    new Tier(101, 200, new BigDecimal("300.00"))),
            true, new BigDecimal("15"), 200, 10, Set.of());

    private static final UUID PLAN_A = UUID.fromString("00000000-0000-0000-0000-00000000aa01");
    private static final UUID PLAN_B = UUID.fromString("00000000-0000-0000-0000-00000000aa02");
    private static final UUID V1 = UUID.fromString("00000000-0000-0000-0000-00000000bb01");
    private static final UUID V2 = UUID.fromString("00000000-0000-0000-0000-00000000bb02");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);

    static PlanVersionTerms fixed(String monthly, int maxCompanies, int maxUsers) {
        return new PlanVersionTerms(PlanPriceStatus.PROVISIONAL, PlanPricingModel.FIXED, new BigDecimal(monthly), List.of(),
                true, new BigDecimal("10"), maxCompanies, maxUsers, Set.of());
    }

    private static PlanAssignmentQuote quote(PlanVersionTerms terms, PlanCycle cycle, Integer tier, long companies) {
        return PlanAssignmentCalculator.quote(1, terms, cycle, tier, companies, 1);
    }

    private static void refused(Runnable call, String code, boolean badRequest) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(PlanAssignmentRefusal.class, refusal -> {
            assertThat(refusal.code()).isEqualTo(code);
            assertThat(refusal.isBadRequest()).isEqualTo(badRequest);
        });
    }

    /** CT-VP-01: "Fixo Teste" monthly 123,45; annual 123,45 × 12 = 1.481,40 × 0,90 = 1.333,26. */
    @Test
    void ctVp01FixedMonthlyAndAnnual() {
        PlanAssignmentQuote monthly = quote(FIXO_TESTE, PlanCycle.MONTHLY, null, 3);
        assertThat(monthly.cycleAmount()).isEqualTo(new BigDecimal("123.45"));
        assertThat(monthly.annualGross()).isNull();
        assertThat(monthly.tier()).isNull();
        assertThat(monthly.calculatedTier()).isNull();

        PlanAssignmentQuote annual = quote(FIXO_TESTE, PlanCycle.ANNUAL, null, 3);
        assertThat(annual.annualGross()).isEqualTo(new BigDecimal("1481.40"));
        assertThat(annual.annualDiscountPercent()).isEqualByComparingTo("10");
        assertThat(annual.cycleAmount()).isEqualTo(new BigDecimal("1333.26"));
        assertThat(annual.monthlyAmount()).isEqualTo(new BigDecimal("123.45"));
    }

    /** CT-VP-02: 234,56 × 12 = 2.814,72 × 0,90 = 2.533,248 → 2.533,25 (HALF_UP); monthly equivalent 211,10. */
    @Test
    void ctVp02AnnualRoundingAndMonthlyEquivalent() {
        PlanAssignmentQuote annual = quote(FIXO_MAIOR, PlanCycle.ANNUAL, null, 0);
        assertThat(annual.annualGross()).isEqualTo(new BigDecimal("2814.72"));
        assertThat(annual.cycleAmount()).isEqualTo(new BigDecimal("2533.25"));
        assertThat(PlanAssignmentCalculator.monthlyEquivalent(annual.cycleAmount())).isEqualTo(new BigDecimal("211.10"));
    }

    /** CT-VP-03: 37 companies, monthly, no tier → 1-50, R$ 100,00, not chosen. */
    @Test
    void ctVp03CalculatedTier() {
        PlanAssignmentQuote quote = quote(FAIXA_TESTE, null, null, 37);
        assertThat(quote.cycle()).isEqualTo(PlanCycle.MONTHLY);
        assertThat(quote.tier()).isEqualTo(new Tier(1, 50, new BigDecimal("100.00")));
        assertThat(quote.calculatedTier()).isEqualTo(quote.tier());
        assertThat(quote.tierChosen()).isFalse();
        assertThat(quote.cycleAmount()).isEqualTo(new BigDecimal("100.00"));
    }

    /** CT-VP-04: tier 51 chosen, annual: 180,00 × 12 = 2.160,00 × 0,85 = 1.836,00; tierChosen. */
    @Test
    void ctVp04ChosenTierAnnual() {
        PlanAssignmentQuote quote = quote(FAIXA_TESTE, PlanCycle.ANNUAL, 51, 37);
        assertThat(quote.tier()).isEqualTo(new Tier(51, 100, new BigDecimal("180.00")));
        assertThat(quote.calculatedTier().fromCompanies()).isEqualTo(1);
        assertThat(quote.tierChosen()).isTrue();
        assertThat(quote.annualGross()).isEqualTo(new BigDecimal("2160.00"));
        assertThat(quote.cycleAmount()).isEqualTo(new BigDecimal("1836.00"));
        // the calculated tier chosen explicitly is not "chosen"
        assertThat(quote(FAIXA_TESTE, null, 1, 37).tierChosen()).isFalse();
    }

    /** CT-VP-05: edges 0, 50, 51, 100, 101. */
    @Test
    void ctVp05TierEdges() {
        assertThat(quote(FAIXA_TESTE, null, null, 0).tier().fromCompanies()).isEqualTo(1);
        assertThat(quote(FAIXA_TESTE, null, null, 50).tier().fromCompanies()).isEqualTo(1);
        assertThat(quote(FAIXA_TESTE, null, null, 51).tier().fromCompanies()).isEqualTo(51);
        assertThat(quote(FAIXA_TESTE, null, null, 100).tier().fromCompanies()).isEqualTo(51);
        assertThat(quote(FAIXA_TESTE, null, null, 101).tier().fromCompanies()).isEqualTo(101);
        // past the last tier (= past MAX_COMPANIES): the last one, and the firm is above the limit
        PlanAssignmentQuote above = quote(FAIXA_TESTE, null, null, 230);
        assertThat(above.tier().fromCompanies()).isEqualTo(101);
        assertThat(above.overLimit()).isTrue();
    }

    /** CT-VP-06: 120 companies and tier 51 → 409 tier.below.usage with the calculated tier 101-200. */
    @Test
    void ctVp06TierBelowUsage() {
        assertThatThrownBy(() -> quote(FAIXA_TESTE, null, 51, 120)).isInstanceOfSatisfying(PlanAssignmentRefusal.class, r -> {
            assertThat(r.code()).isEqualTo("error.platform.plan.assignment.tier.below.usage");
            assertThat(r.isBadRequest()).isFalse();
            assertThat(r.extras()).containsEntry("companiesInUse", 120L).containsEntry("calculatedTierFrom", 101)
                    .containsEntry("calculatedTierTo", 200);
            assertThat(r.args()).containsExactly("120", "101", "200");
        });
    }

    /** CT-VP-07: a tier on FIXED, or a tier the version doesn't have → 400 tier.invalid. */
    @Test
    void ctVp07InvalidTier() {
        refused(() -> quote(FIXO_TESTE, null, 1, 3), "error.platform.plan.assignment.tier.invalid", true);
        refused(() -> quote(FAIXA_TESTE, null, 60, 3), "error.platform.plan.assignment.tier.invalid", true);
    }

    /** CT-VP-08: TO_DEFINE → 400 price.missing; annual on a version without it → 400 cycle.unavailable. */
    @Test
    void ctVp08PriceAndCycle() {
        refused(() -> quote(PlanVersionTerms.EMPTY, null, null, 3), "error.platform.plan.assignment.price.missing", true);
        PlanVersionTerms noAnnual = new PlanVersionTerms(PlanPriceStatus.FINAL, PlanPricingModel.FIXED,
                new BigDecimal("50.00"), List.of(), false, null, null, null, Set.of());
        refused(() -> quote(noAnnual, PlanCycle.ANNUAL, null, 3), "error.platform.plan.assignment.cycle.unavailable", true);
        assertThat(quote(noAnnual, PlanCycle.MONTHLY, null, 3).cycleAmount()).isEqualTo(new BigDecimal("50.00"));
    }

    /** CT-VP-09: today 2026-11-30 - first assignment from 2025-11-30 to 2027-01-29. */
    @Test
    void ctVp09StartWindow() {
        assertThat(PlanAssignmentCalculator.checkStart(LocalDate.of(2025, 11, 30), TODAY, null)).isEqualTo("2025-11-30");
        assertThat(PlanAssignmentCalculator.checkStart(LocalDate.of(2027, 1, 29), TODAY, null)).isEqualTo("2027-01-29");
        assertThat(PlanAssignmentCalculator.checkStart(null, TODAY, null)).isEqualTo(TODAY);
        for (LocalDate outside : List.of(LocalDate.of(2025, 11, 29), LocalDate.of(2027, 1, 30))) {
            assertThatThrownBy(() -> PlanAssignmentCalculator.checkStart(outside, TODAY, null))
                    .isInstanceOfSatisfying(PlanAssignmentRefusal.class, r -> {
                        assertThat(r.code()).isEqualTo("error.platform.plan.assignment.start.invalid");
                        assertThat(r.extras()).containsEntry("minDate", "2025-11-30").containsEntry("maxDate", "2027-01-29");
                        assertThat(r.args()).containsExactly("30/11/2025", "29/01/2027");
                    });
        }
    }

    /** CT-VP-11 / CT-VP-12: a change starts at max(today, current start) - never before the current one. */
    @Test
    void ctVp11And12ChangeWindow() {
        PlanAssignmentCalculator.Current since = current(PLAN_A, V1, null, PlanCycle.MONTHLY, "123.45", LocalDate.of(2026, 11, 1));
        assertThat(PlanAssignmentCalculator.startWindow(TODAY, since))
                .isEqualTo(new PlanAssignmentCalculator.StartWindow(TODAY, LocalDate.of(2027, 1, 29)));
        assertThat(PlanAssignmentCalculator.checkStart(LocalDate.of(2026, 12, 15), TODAY, since)).isEqualTo("2026-12-15");
        refused(() -> PlanAssignmentCalculator.checkStart(LocalDate.of(2026, 11, 29), TODAY, since),
                "error.platform.plan.assignment.start.invalid", true);

        PlanAssignmentCalculator.Current future = current(PLAN_A, V1, null, PlanCycle.MONTHLY, "123.45", LocalDate.of(2026, 12, 20));
        assertThat(PlanAssignmentCalculator.checkStart(LocalDate.of(2026, 12, 20), TODAY, future)).isEqualTo("2026-12-20");
        refused(() -> PlanAssignmentCalculator.checkStart(LocalDate.of(2026, 12, 19), TODAY, future),
                "error.platform.plan.assignment.start.invalid", true);
    }

    /** CT-VP-13: PLAN_CHANGE UP / DOWN, VERSION_MIGRATION, TIER_CHANGE UP, CYCLE_CHANGE LATERAL; INITIAL has no direction. */
    @Test
    void ctVp13KindAndDirection() {
        assertThat(PlanAssignmentCalculator.change(null, PLAN_A, V1, quote(FIXO_TESTE, null, null, 3)))
                .isEqualTo(new PlanAssignmentCalculator.Change(PlanAssignmentKind.INITIAL, null));

        PlanAssignmentCalculator.Current fixoTeste = current(PLAN_A, V1, null, PlanCycle.MONTHLY, "123.45", TODAY);
        assertThat(PlanAssignmentCalculator.change(fixoTeste, PLAN_B, V2, quote(FIXO_MAIOR, null, null, 3)))
                .isEqualTo(new PlanAssignmentCalculator.Change(PlanAssignmentKind.PLAN_CHANGE, PlanAssignmentDirection.UP));
        PlanAssignmentCalculator.Current fixoMaior = current(PLAN_B, V2, null, PlanCycle.MONTHLY, "234.56", TODAY);
        assertThat(PlanAssignmentCalculator.change(fixoMaior, PLAN_A, V1, quote(FIXO_TESTE, null, null, 3)))
                .isEqualTo(new PlanAssignmentCalculator.Change(PlanAssignmentKind.PLAN_CHANGE, PlanAssignmentDirection.DOWN));

        PlanAssignmentCalculator.Current faixaV1 = current(PLAN_A, V1, 1, PlanCycle.MONTHLY, "100.00", TODAY);
        assertThat(PlanAssignmentCalculator.change(faixaV1, PLAN_A, V2, quote(FAIXA_TESTE, null, null, 37)).kind())
                .isEqualTo(PlanAssignmentKind.VERSION_MIGRATION);
        assertThat(PlanAssignmentCalculator.change(faixaV1, PLAN_A, V1, quote(FAIXA_TESTE, null, 51, 37)))
                .isEqualTo(new PlanAssignmentCalculator.Change(PlanAssignmentKind.TIER_CHANGE, PlanAssignmentDirection.UP));
        assertThat(PlanAssignmentCalculator.change(faixaV1, PLAN_A, V1, quote(FAIXA_TESTE, PlanCycle.ANNUAL, null, 37)))
                .isEqualTo(new PlanAssignmentCalculator.Change(PlanAssignmentKind.CYCLE_CHANGE, PlanAssignmentDirection.LATERAL));
    }

    /** CT-VP-14: the same version, tier and cycle → 409 unchanged. */
    @Test
    void ctVp14Unchanged() {
        PlanAssignmentCalculator.Current faixaV1 = current(PLAN_A, V1, 1, PlanCycle.MONTHLY, "100.00", TODAY);
        refused(() -> PlanAssignmentCalculator.change(faixaV1, PLAN_A, V1, quote(FAIXA_TESTE, null, null, 37)),
                "error.platform.plan.assignment.unchanged", false);
    }

    /** VP-RN-10: equal to the limit is not above; one more is. */
    @Test
    void overLimitIsStrictlyAbove() {
        assertThat(quote(FIXO_TESTE, null, null, 10).overLimit()).isFalse();
        assertThat(quote(FIXO_TESTE, null, null, 11).companiesOver()).isTrue();
        PlanAssignmentQuote users = PlanAssignmentCalculator.quote(1, FIXO_TESTE, null, null, 3, 3);
        assertThat(users.usersOver()).isTrue();
        assertThat(users.companiesOver()).isFalse();
    }

    /** VP-RN-14 / CA-VP-16: usage above the contracted tier is a mismatch; a tier chosen above the usage is not. */
    @Test
    void tierMismatch() {
        assertThat(PlanAssignmentCalculator.tierMismatch(FAIXA_TESTE, 1, 51)).contains(new Tier(51, 100, new BigDecimal("180.00")));
        assertThat(PlanAssignmentCalculator.tierMismatch(FAIXA_TESTE, 1, 50)).isEmpty();
        assertThat(PlanAssignmentCalculator.tierMismatch(FAIXA_TESTE, 51, 37)).isEmpty();
        assertThat(PlanAssignmentCalculator.tierMismatch(FIXO_TESTE, null, 37)).isEmpty();
    }

    private static PlanAssignmentCalculator.Current current(UUID plan, UUID version, Integer tierFrom, PlanCycle cycle,
                                                            String monthly, LocalDate startsOn) {
        return new PlanAssignmentCalculator.Current(plan, version, tierFrom, cycle, new BigDecimal(monthly), startsOn);
    }
}
