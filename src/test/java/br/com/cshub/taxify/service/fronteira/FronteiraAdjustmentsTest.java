package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.domain.fronteira.FronteiraAdjustment;
import br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs;
import br.com.cshub.taxify.dto.fronteira.FronteiraDTOs.Result;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs.NoteCalc;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static br.com.cshub.taxify.service.fronteira.AdjustmentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

/** AJ-RN-10 to 14, 20, 22 with the numbers of the spec 2026-12-30 (section 11): pure, no database. */
class FronteiraAdjustmentsTest {

    private final UUID doc = UUID.randomUUID();

    @Test
    void ct01ZeroingTheNoteSetsEveryValueToZeroAndKeepsTheOriginalMemory() {
        NoteCalc raw = n1();
        FronteiraAdjustments.Applied applied = FronteiraAdjustments.apply(raw, List.of(zeroOfNote(doc, "550.00"))).orElseThrow();
        NoteCalc calc = applied.calc();

        assertThat(calc.valor()).isEqualByComparingTo("0.00");
        assertThat(calc.minimo()).isEqualByComparingTo("0.00");
        assertThat(calc.maximo()).isEqualByComparingTo("0.00");
        assertThat(calc.conferido()).isTrue();
        assertThat(calc.semRegra()).isFalse();
        assertThat(calc.valorCalculado()).isEqualByComparingTo("550.00");
        assertThat(calc.selo()).isEqualTo("Zerado manualmente");
        assertThat(calc.ajuste().selo()).isEqualTo("Zerado manualmente");
        assertThat(calc.ajuste().calculoMudou()).isFalse();
        assertThat(calc.itens()).isEqualTo(raw.itens());
        // 550,00 charged against 0,00: more than the 0,03 tolerance
        assertThat(FronteiraService.resultado(d("550.00"), liveNote(), calc)).isEqualTo(Result.COBROU_A_MAIS);
        assertThat(line(1, "R1", "1", "550.00", calc).diferenca()).isEqualByComparingTo("550.00");
    }

    @Test
    void ct02AdjustingOneItemChangesOnlyThatItemAndTheNoteSumsIt() {
        FronteiraAdjustments.Applied applied = FronteiraAdjustments.apply(n2(),
                List.of(itemValue(doc, 2, "40.00", "100.00", "Regime especial do fornecedor (fictício)"))).orElseThrow();
        NoteCalc calc = applied.calc();

        assertThat(calc.itens().get(0).valor()).isEqualByComparingTo("200.00");
        assertThat(calc.itens().get(0).ajuste()).isNull();
        assertThat(calc.itens().get(1).valor()).isEqualByComparingTo("40.00");
        assertThat(calc.itens().get(1).minimo()).isEqualByComparingTo("40.00");
        assertThat(calc.itens().get(1).maximo()).isEqualByComparingTo("40.00");
        assertThat(calc.itens().get(1).valorCalculado()).isEqualByComparingTo("100.00");
        assertThat(calc.itens().get(1).selo()).isEqualTo("Ajustado manualmente");
        assertThat(calc.valor()).isEqualByComparingTo("240.00");
        assertThat(calc.minimo()).isEqualByComparingTo("239.99");
        assertThat(calc.maximo()).isEqualByComparingTo("240.01");
        assertThat(calc.valorCalculado()).isEqualByComparingTo("300.00");
        assertThat(calc.ajuste()).isNull();
        assertThat(calc.ajustado()).isTrue();
        assertThat(calc.itensAjustados()).isEqualTo(1);
        assertThat(calc.selo()).isEqualTo("Ajustado manualmente · 1 item");
        assertThat(FronteiraService.resultado(d("300.00"), liveNote(), calc)).isEqualTo(Result.COBROU_A_MAIS);
        assertThat(line(1, "R1", "2", "300.00", calc).diferenca()).isEqualByComparingTo("60.00");
    }

    @Test
    void ct03TheMonthTotalsSumTheOriginalAndTheAdjustedOfTheAdjustedNotes() {
        FronteiraAdjustments.Totals totals = new FronteiraAdjustments.Totals();
        totals.add(FronteiraAdjustments.apply(n1(), List.of(zeroOfNote(doc, "550.00"))).orElseThrow());
        totals.add(FronteiraAdjustments.apply(n2(), List.of(itemValue(doc, 2, "40.00", "100.00", REASON))).orElseThrow());
        FronteiraAdjustmentDTOs.AdjustmentTotals built = totals.build();

        assertThat(built.notas()).isEqualTo(2);
        assertThat(built.itens()).isEqualTo(1);
        assertThat(built.icmsCalculadoOriginal()).isEqualByComparingTo("850.00");
        assertThat(built.icmsAjustado()).isEqualByComparingTo("240.00");
        assertThat(built.diferenca()).isEqualByComparingTo("-610.00");
        assertThat(built.calculoMudou()).isZero();
    }

    @Test
    void ct07AnAdjustmentAboveTheChargeIsChargedBelow() {
        NoteCalc calc = FronteiraAdjustments.apply(n3(),
                List.of(adjustment(doc, 0, br.com.cshub.taxify.enumerated.FronteiraAdjustmentMode.VALOR, "130.00", "100.00", REASON)))
                .orElseThrow().calc();

        assertThat(calc.selo()).isEqualTo("Ajustado manualmente");
        assertThat(FronteiraService.resultado(d("120.00"), liveNote(), calc)).isEqualTo(Result.COBROU_A_MENOS);
    }

    @Test
    void ct09ACalculationThatChangedKeepsTheAdjustmentAndWarns() {
        // adjusted when Taxify calculated 550,00; the rules changed and now it is 560,00
        NoteCalc nowN1 = note(item(1, "560.00", "559.98", "560.02", "MERCADORIA"));
        FronteiraAdjustments.Applied applied = FronteiraAdjustments.apply(nowN1, List.of(zeroOfNote(doc, "550.00"))).orElseThrow();

        assertThat(applied.calc().valor()).isEqualByComparingTo("0.00");
        assertThat(applied.calc().ajuste().valorCalculadoNoAjuste()).isEqualByComparingTo("550.00");
        assertThat(applied.calc().ajuste().valorCalculadoAtual()).isEqualByComparingTo("560.00");
        assertThat(applied.calc().ajuste().calculoMudou()).isTrue();
        assertThat(applied.calc().calculoMudou()).isTrue();

        FronteiraAdjustments.Totals totals = new FronteiraAdjustments.Totals();
        totals.add(applied);
        totals.add(FronteiraAdjustments.apply(n2(), List.of(itemValue(doc, 2, "40.00", "100.00", REASON))).orElseThrow());
        assertThat(totals.build().icmsCalculadoOriginal()).isEqualByComparingTo("860.00");
        assertThat(totals.build().calculoMudou()).isEqualTo(1);
    }

    @Test
    void sameCalculationScaleTwoIsNotAChange() {
        assertThat(FronteiraAdjustments.calculationChanged(d("550.00"), d("550.0"))).isFalse();
        assertThat(FronteiraAdjustments.calculationChanged(d("550.00"), d("550.01"))).isTrue();
        assertThat(FronteiraAdjustments.calculationChanged(d("550.00"), null)).isTrue();
    }

    @Test
    void ct10ANoteThatLostItsRuleStaysAdjustedWithoutAnOriginalValue() {
        NoteCalc withoutRule = note(item(1, "0.00", "0.00", "0.00", "SEM_REGRA"));
        assertThat(withoutRule.semRegra()).isTrue();
        assertThat(withoutRule.valorCalculado()).isNull();

        FronteiraAdjustments.Applied applied = FronteiraAdjustments.apply(withoutRule, List.of(zeroOfNote(doc, "550.00"))).orElseThrow();
        assertThat(applied.calc().semRegra()).isFalse();
        assertThat(applied.calc().ajuste().valorCalculadoAtual()).isNull();
        assertThat(applied.calc().ajuste().calculoMudou()).isTrue();
        assertThat(applied.original()).isEqualByComparingTo("0.00");
    }

    @Test
    void ct10AnItemAdjustmentOnlyCoversItsItemSoAnotherItemWithoutRuleKeepsTheNoteWithoutRule() {
        NoteCalc half = note(item(1, "0.00", "0.00", "0.00", "SEM_REGRA"), item(2, "100.00", "100.00", "100.00", "MERCADORIA"));
        NoteCalc calc = FronteiraAdjustments.apply(half, List.of(itemValue(doc, 2, "40.00", "100.00", REASON))).orElseThrow().calc();

        assertThat(calc.semRegra()).isTrue();
        assertThat(calc.valor()).isEqualByComparingTo("40.00");
        assertThat(calc.itens().get(1).ajuste().valorCalculadoAtual()).isEqualByComparingTo("100.00");
        assertThat(FronteiraService.resultado(d("300.00"), liveNote(), calc)).isEqualTo(Result.SEM_REGRA);
    }

    @Test
    void anAdjustmentWithoutItsTargetIsInert() {
        assertThat(FronteiraAdjustments.apply(n2(), List.of(itemValue(doc, 9, "1.00", "100.00", REASON)))).isEmpty();
        assertThat(FronteiraAdjustments.apply(note(), List.of(zeroOfNote(doc, "0.00")))).isEmpty();
        assertThat(FronteiraAdjustments.apply(null, List.of(zeroOfNote(doc, "0.00")))).isEmpty();
        assertThat(FronteiraAdjustments.apply(n1(), List.of())).isEqualTo(Optional.empty());
    }

    @Test
    void withoutAnyAdjustmentTheOriginalCalculationCarriesItsOwnValue() {
        NoteCalc raw = n2();
        assertThat(raw.valorCalculado()).isEqualByComparingTo("300.00");
        assertThat(raw.ajustado()).isFalse();
        assertThat(raw.selo()).isNull();
        assertThat(raw.itens().get(0).valorCalculado()).isEqualByComparingTo("200.00");
        assertThat(raw.itens().get(0).ajuste()).isNull();
    }
}
