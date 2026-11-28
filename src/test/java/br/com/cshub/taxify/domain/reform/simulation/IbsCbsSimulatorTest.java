package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.domain.reform.IbsCbsRateValues;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulation.TaxLine;
import br.com.cshub.taxify.enumerated.IbsCbsSimulatedTax;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationOutcome;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationReason;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationResultType;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationWarning;
import br.com.cshub.taxify.enumerated.NcmSituation;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.RATE_2026;
import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.RATE_2027;
import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.RATE_2028;
import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.RATE_2029;
import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.TEST_V1;
import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.TEST_V1_STALE;
import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.catalog;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CA-RN-03 to CA-RN-09 (spec 2026-11-28) with the numbers of section 10 (CT-CA-01 to CT-CA-11 and 19 to 22): the
 * fictitious table "TESTE v1" and the fictitious rates of 2027 to 2029; 2026 is the real LAW row.
 */
class IbsCbsSimulatorTest {

    private static final String NCM = "10063021";

    @Test
    void ct01OnlyNcmIsFullTaxation() {
        IbsCbsSimulation result = simulate(2026, "1000.00", null, NCM, null, RATE_2026, ClassCodeLookup.noTable());
        assertThat(result.outcome()).isEqualTo(IbsCbsSimulationOutcome.CALCULATED);
        assertThat(result.resultType()).isEqualTo(IbsCbsSimulationResultType.OFFICIAL);
        assertAmounts(result, "9.00", "1.00", "0.00", "1.00", "10.00");
        assertThat(result.appliedCst()).isEqualTo("000");
        assertThat(result.warnings()).containsExactly(IbsCbsSimulationWarning.NO_CLASS_CODE, IbsCbsSimulationWarning.TEST_YEAR,
                IbsCbsSimulationWarning.SIMULATION_ONLY);
        assertThat(result.ncm().situation()).isEqualTo(NcmSituation.NOT_CHECKED);
    }

    @Test
    void ct02RoundsEachTaxToCents() {
        IbsCbsSimulation result = simulate(2026, "1234.56", null, NCM, null, RATE_2026, ClassCodeLookup.noTable());
        assertAmounts(result, "11.11", "1.23", "0.00", "1.23", "12.34");
    }

    @Test
    void ct03ReducedCstAppliesEachReduction() {
        IbsCbsSimulation result = simulate(2026, "1000.00", "200010", null, LocalDate.of(2026, 3, 10), RATE_2026, null);
        assertAmounts(result, "3.60", "0.60", "0.00", "0.60", "4.20");
        TaxLine cbs = result.taxes().get(0);
        TaxLine state = result.taxes().get(1);
        TaxLine municipal = result.taxes().get(2);
        assertThat(cbs.tax()).isEqualTo(IbsCbsSimulatedTax.CBS);
        assertThat(cbs.reduction()).isEqualByComparingTo("60");
        assertThat(cbs.effectiveRate()).isEqualByComparingTo("0.36");
        assertThat(state.tax()).isEqualTo(IbsCbsSimulatedTax.IBS_STATE);
        assertThat(state.reduction()).isEqualByComparingTo("40");
        assertThat(state.effectiveRate()).isEqualByComparingTo("0.06");
        assertThat(municipal.tax()).isEqualTo(IbsCbsSimulatedTax.IBS_MUNICIPAL);
        assertThat(municipal.reduction()).as("the IBS reduction also goes to the municipal IBS").isEqualByComparingTo("40");
        assertThat(result.warnings()).containsExactly(IbsCbsSimulationWarning.TEST_YEAR, IbsCbsSimulationWarning.SIMULATION_ONLY);
    }

    @Test
    void ct04RoundsHalfUp() {
        IbsCbsSimulation result = simulate(2026, "12.50", "200010", null, LocalDate.of(2026, 3, 10), RATE_2026, null);
        assertAmounts(result, "0.05", "0.01", "0.00", "0.01", "0.06");
    }

    @Test
    void ct05EstimateYearIsReference() {
        IbsCbsSimulation result = simulate(2028, "1000.00", "200050", null, null, RATE_2028, null);
        assertAmounts(result, "32.00", "6.00", "3.00", "9.00", "41.00");
        assertThat(result.resultType()).isEqualTo(IbsCbsSimulationResultType.REFERENCE);
        assertThat(result.warnings()).containsExactly(IbsCbsSimulationWarning.RATE_NOT_LAW, IbsCbsSimulationWarning.SIMULATION_ONLY);
    }

    @Test
    void ct06FullCstIn2027() {
        IbsCbsSimulation result = simulate(2027, "1000.00", "000001", null, null, RATE_2027, null);
        assertAmounts(result, "88.00", "1.00", "0.00", "1.00", "89.00");
        assertThat(result.resultType()).isEqualTo(IbsCbsSimulationResultType.REFERENCE);
        assertThat(result.warnings()).doesNotContain(IbsCbsSimulationWarning.REDUCTION_IGNORED, IbsCbsSimulationWarning.TEST_YEAR);
    }

    @Test
    void ct07FullCstIgnoresTheReductionOfTheRow() {
        IbsCbsSimulation result = simulate(2026, "1000.00", "000002", null, null, RATE_2026, null);
        assertAmounts(result, "9.00", "1.00", "0.00", "1.00", "10.00");
        assertThat(result.ibsReduction()).isZero();
        assertThat(result.cbsReduction()).isZero();
        assertThat(result.warnings()).containsExactly(IbsCbsSimulationWarning.REDUCTION_IGNORED, IbsCbsSimulationWarning.TEST_YEAR,
                IbsCbsSimulationWarning.SIMULATION_ONLY);
    }

    @Test
    void ct08ReducedCstWithoutOneReductionIsNotCalculated() {
        IbsCbsSimulation result = simulate(2026, "1000.00", "200040", null, null, RATE_2026, null);
        assertNotCalculated(result, IbsCbsSimulationReason.REDUCTION_MISSING);
    }

    @Test
    void ct09OtherCstIsNotSimulated() {
        IbsCbsSimulation result = simulate(2026, "1000.00", "410001", null, null, RATE_2026, null);
        assertNotCalculated(result, IbsCbsSimulationReason.CST_NOT_SIMULATED);
        assertThat(result.appliedCst()).isEqualTo("410");
        assertThat(result.classification().row().cstDescription()).isEqualTo("Teste: CST 410");
    }

    @Test
    void ct10UnknownCode() {
        assertNotCalculated(simulate(2026, "1000.00", "999999", null, null, RATE_2026, null),
                IbsCbsSimulationReason.CLASS_CODE_UNKNOWN);
    }

    @Test
    void ct11CodeInForceOnNoDayOfTheYear() {
        assertNotCalculated(simulate(2026, "1000.00", "200050", null, null, RATE_2026, null),
                IbsCbsSimulationReason.CLASS_CODE_NOT_IN_FORCE);
    }

    @Test
    void ct13TheDayAfterTheEndIsNotInForce() {
        assertAmounts(simulate(2026, "1000.00", "200010", null, LocalDate.of(2026, 6, 30), RATE_2026, null),
                "3.60", "0.60", "0.00", "0.60", "4.20");
        assertNotCalculated(simulate(2026, "1000.00", "200010", null, LocalDate.of(2026, 7, 1), RATE_2026, null),
                IbsCbsSimulationReason.CLASS_CODE_NOT_IN_FORCE);
    }

    @Test
    void ct12TheSimulatorRefusesAnEvaluationThatNeedsTheDate() {
        ClassCodeEvaluation needsDate = ClassCodeEvaluator.evaluate("200010", catalog(TEST_V1).lookup("200010"), 2026, null);
        assertThatThrownBy(() -> IbsCbsSimulator.simulate(input(2026, "1000.00", "200010", null, null), RATE_2026, needsDate,
                NcmLookup.notInformed())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ct19NoRateForTheYear() {
        IbsCbsSimulation result = simulate(2030, "1000.00", null, NCM, null, null, ClassCodeLookup.noTable());
        assertNotCalculated(result, IbsCbsSimulationReason.NO_RATE_FOR_YEAR);
        assertThat(result.rate()).isNull();
    }

    @Test
    void ct20PendingYearWithOnlyCbs() {
        IbsCbsSimulation result = simulate(2029, "1000.00", null, NCM, null, RATE_2029, ClassCodeLookup.noTable());
        assertNotCalculated(result, IbsCbsSimulationReason.RATE_INCOMPLETE);
        assertThat(result.warnings()).doesNotContain(IbsCbsSimulationWarning.RATE_NOT_LAW);
    }

    @Test
    void ct21AndCa03NoTableWithACode() {
        IbsCbsSimulation result = simulate(2026, "1000.00", "200010", null, null, RATE_2026, ClassCodeLookup.noTable());
        assertNotCalculated(result, IbsCbsSimulationReason.CLASS_TABLE_MISSING);
    }

    @Test
    void ct22StaleTableStillCalculatesWithTheWarning() {
        IbsCbsSimulation result = simulate(2026, "1000.00", "200010", null, LocalDate.of(2026, 3, 10), RATE_2026,
                catalog(TEST_V1_STALE).lookup("200010"));
        assertAmounts(result, "3.60", "0.60", "0.00", "0.60", "4.20");
        assertThat(result.warnings()).containsExactly(IbsCbsSimulationWarning.CLASS_TABLE_STALE,
                IbsCbsSimulationWarning.TEST_YEAR, IbsCbsSimulationWarning.SIMULATION_ONLY);
    }

    @Test
    void bothReasonsWhenTheRateAndTheCodeFail() {
        IbsCbsSimulation result = simulate(2030, "1000.00", "999999", null, null, null, null);
        assertThat(result.reasons()).containsExactly(IbsCbsSimulationReason.NO_RATE_FOR_YEAR,
                IbsCbsSimulationReason.CLASS_CODE_UNKNOWN);
    }

    @Test
    void ncmWarningsNeverStopTheCalculation() {
        IbsCbsSimulationInput input = input(2026, "1000.00", null, NCM, null);
        ClassCodeEvaluation none = ClassCodeEvaluator.evaluate(null, ClassCodeLookup.noTable(), 2026, null);
        IbsCbsSimulation unknown = IbsCbsSimulator.simulate(input, RATE_2026, none,
                new NcmLookup(NcmSituation.UNKNOWN, NCM, null, "NCM v1"));
        IbsCbsSimulation notInForce = IbsCbsSimulator.simulate(input, RATE_2026, none,
                new NcmLookup(NcmSituation.NOT_IN_FORCE, NCM, "Arroz", "NCM v1"));
        assertThat(unknown.calculated()).isTrue();
        assertThat(unknown.warnings()).containsExactly(IbsCbsSimulationWarning.NO_CLASS_CODE, IbsCbsSimulationWarning.NCM_UNKNOWN,
                IbsCbsSimulationWarning.TEST_YEAR, IbsCbsSimulationWarning.SIMULATION_ONLY);
        assertThat(notInForce.calculated()).isTrue();
        assertThat(notInForce.warnings()).contains(IbsCbsSimulationWarning.NCM_NOT_IN_FORCE);
    }

    // ------------------------------------------------------------------ helpers

    private static IbsCbsSimulation simulate(int year, String amount, String classCode, String ncm, LocalDate date,
                                             IbsCbsRateValues rate, ClassCodeLookup lookup) {
        ClassCodeLookup used = lookup != null ? lookup : catalog(TEST_V1).lookup(classCode);
        IbsCbsSimulationInput input = input(year, amount, classCode, ncm, date);
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate(classCode, used, year, date);
        NcmLookup ncmLookup = ncm == null ? NcmLookup.notInformed() : NcmLookup.notChecked(ncm);
        return IbsCbsSimulator.simulate(input, rate, evaluation, ncmLookup);
    }

    private static IbsCbsSimulationInput input(int year, String amount, String classCode, String ncm, LocalDate date) {
        return new IbsCbsSimulationInput(year, new BigDecimal(amount), classCode, ncm, date);
    }

    private static void assertAmounts(IbsCbsSimulation result, String cbs, String state, String municipal, String ibs,
                                      String total) {
        assertThat(result.outcome()).as(result.reasons().toString()).isEqualTo(IbsCbsSimulationOutcome.CALCULATED);
        assertThat(result.reasons()).isEmpty();
        assertThat(result.taxes()).extracting(TaxLine::tax)
                .containsExactly(IbsCbsSimulatedTax.CBS, IbsCbsSimulatedTax.IBS_STATE, IbsCbsSimulatedTax.IBS_MUNICIPAL);
        assertThat(result.totals().cbsAmount()).isEqualTo(new BigDecimal(cbs));
        assertThat(result.totals().ibsStateAmount()).isEqualTo(new BigDecimal(state));
        assertThat(result.totals().ibsMunicipalAmount()).isEqualTo(new BigDecimal(municipal));
        assertThat(result.totals().ibsAmount()).isEqualTo(new BigDecimal(ibs));
        assertThat(result.totals().totalAmount()).isEqualTo(new BigDecimal(total));
        assertThat(result.taxes()).extracting(TaxLine::amount)
                .containsExactly(new BigDecimal(cbs), new BigDecimal(state), new BigDecimal(municipal));
    }

    private static void assertNotCalculated(IbsCbsSimulation result, IbsCbsSimulationReason reason) {
        assertThat(result.outcome()).isEqualTo(IbsCbsSimulationOutcome.NOT_CALCULATED);
        assertThat(result.reasons()).containsExactly(reason);
        assertThat(result.resultType()).isNull();
        assertThat(result.taxes()).isEmpty();
        assertThat(result.totals()).isNull();
    }
}
