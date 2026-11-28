package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.enumerated.ClassCodeSituation;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.TEST_V1;
import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.lookup;
import static br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** CA-RN-04 (spec 2026-11-28) over the fictitious table "TESTE v1" of section 10. */
class ClassCodeEvaluatorTest {

    @Test
    void noCodeIsNotInformed() {
        assertThat(ClassCodeEvaluator.evaluate(null, ClassCodeLookup.noTable(), 2026, null).situation())
                .isEqualTo(ClassCodeSituation.NOT_INFORMED);
    }

    @Test
    void noTableActivated() { // CT-CA-21
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("200010", ClassCodeLookup.noTable(), 2026, null);
        assertThat(evaluation.situation()).isEqualTo(ClassCodeSituation.NO_TABLE);
        assertThat(evaluation.citedTable()).isNull();
    }

    @Test
    void unknownCode() { // CT-CA-10
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("999999", lookup("999999"), 2026, null);
        assertThat(evaluation.situation()).isEqualTo(ClassCodeSituation.UNKNOWN);
        assertThat(evaluation.citedTable()).isEqualTo(TEST_V1);
    }

    @Test
    void inForceOnTheOperationDate() { // CT-CA-03
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("200010", lookup("200010"), 2026, LocalDate.of(2026, 3, 10));
        assertThat(evaluation.situation()).isEqualTo(ClassCodeSituation.IN_FORCE);
        assertThat(evaluation.row().ibsReduction()).isEqualByComparingTo("40");
        assertThat(evaluation.row().cbsReduction()).isEqualByComparingTo("60");
    }

    @Test
    void validityTurnsAtTheEndOfJune() { // CT-CA-13
        assertThat(ClassCodeEvaluator.evaluate("200010", lookup("200010"), 2026, LocalDate.of(2026, 6, 30)).situation())
                .isEqualTo(ClassCodeSituation.IN_FORCE);
        assertThat(ClassCodeEvaluator.evaluate("200010", lookup("200010"), 2026, LocalDate.of(2026, 7, 1)).situation())
                .isEqualTo(ClassCodeSituation.NOT_IN_FORCE);
    }

    @Test
    void withoutDateInForceOnNoDayOfTheYear() { // CT-CA-11
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("200050", lookup("200050"), 2026, null);
        assertThat(evaluation.situation()).isEqualTo(ClassCodeSituation.NOT_IN_FORCE);
        assertThat(evaluation.requiresDate()).isFalse();
    }

    @Test
    void withoutDateInForceTheWholeYear() { // CT-CA-05: 200050 in 2028
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("200050", lookup("200050"), 2028, null);
        assertThat(evaluation.situation()).isEqualTo(ClassCodeSituation.IN_FORCE);
    }

    @Test
    void withoutDateInForceOnlyPartOfTheYearAsksForTheDate() { // CT-CA-12
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("200010", lookup("200010"), 2026, null);
        assertThat(evaluation.requiresDate()).isTrue();
        assertThat(evaluation.situation()).isNull();
        assertThat(evaluation.periods()).containsExactly(new ClassCodePeriod(LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 6, 30), "200", new BigDecimal("40"), new BigDecimal("60")));
    }

    @Test
    void withoutDateTwoContiguousRowsWithTheSameReductionsCoverTheYear() {
        ClassCodeLookup lookup = ClassCodeLookup.found(TEST_V1, TEST_V1, List.of(
                row("200", "200077", "2026-07-01", null, "40", "60.0000", "segunda"),
                row("200", "200077", "2025-01-01", "2026-06-30", "40.00", "60", "primeira")));
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("200077", lookup, 2026, null);
        assertThat(evaluation.situation()).isEqualTo(ClassCodeSituation.IN_FORCE);
        assertThat(evaluation.row().description()).isEqualTo("primeira");
    }

    @Test
    void withoutDateDifferentReductionsAlongTheYearAskForTheDate() {
        ClassCodeLookup lookup = ClassCodeLookup.found(TEST_V1, TEST_V1, List.of(
                row("200", "200078", "2026-01-01", "2026-06-30", "40", "60", "primeira"),
                row("200", "200078", "2026-07-01", null, "30", "60", "segunda")));
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("200078", lookup, 2026, null);
        assertThat(evaluation.requiresDate()).isTrue();
        assertThat(evaluation.periods()).hasSize(2);
        assertThat(evaluation.periods().get(0).validFrom()).isEqualTo(LocalDate.of(2026, 1, 1));
    }

    @Test
    void withoutDateAGapInsideTheYearAsksForTheDate() {
        ClassCodeLookup lookup = ClassCodeLookup.found(TEST_V1, TEST_V1, List.of(
                row("200", "200079", "2026-01-01", "2026-03-31", "40", "60", "primeira"),
                row("200", "200079", "2026-05-01", null, "40", "60", "segunda")));
        assertThat(ClassCodeEvaluator.evaluate("200079", lookup, 2026, null).requiresDate()).isTrue();
    }

    @Test
    void withoutDateADifferentCstAlongTheYearAsksForTheDateWithTheCstOfEachPeriod() {
        ClassCodeLookup lookup = ClassCodeLookup.found(TEST_V1, TEST_V1, List.of(
                row("200", "200081", "2026-01-01", "2026-06-30", "40", "60", "primeira"),
                row("201", "200081", "2026-07-01", null, "40", "60", "segunda")));
        ClassCodeEvaluation evaluation = ClassCodeEvaluator.evaluate("200081", lookup, 2026, null);
        assertThat(evaluation.requiresDate()).isTrue();
        assertThat(evaluation.periods()).extracting(ClassCodePeriod::cst).containsExactly("200", "201");
    }

    /** The F1a import refuses overlapping rows: two in force on the same day are a broken catalog, never a choice. */
    @Test
    void overlappingRowsAreABrokenCatalog() {
        ClassCodeLookup lookup = ClassCodeLookup.found(TEST_V1, TEST_V1, List.of(
                row("200", "200080", "2026-01-01", null, "40", "60", "antiga"),
                row("200", "200080", "2026-03-01", null, "30", "50", "nova")));
        assertThatThrownBy(() -> ClassCodeEvaluator.evaluate("200080", lookup, 2026, LocalDate.of(2026, 3, 10)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ClassCodeEvaluator.evaluate("200080", lookup, 2026, null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ClassCodeEvaluator.evaluate("200080", lookup, 2026, LocalDate.of(2026, 2, 10)).row().description())
                .isEqualTo("antiga");
    }
}
