package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.Block;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.BlockMemory;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.Grouping;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.NoteTotals;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.ResolvedItem;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.XmlItem;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The 1000 blocks and the accounting value (P-DOM-03/04, DOM-RN-14/15; CT-DOM-01, 11 and 12). Fictitious data. */
class EntryBlocksTest {

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    private static CfopResolution resolved(String cfop, String supplierCfop) {
        return new CfopResolution(null, cfop, RuleType.GERAL, "r", cfop, null, supplierCfop, "2");
    }

    private static ResolvedItem item(int number, String cfop, String supplierCfop, ItemAmounts amounts, String icms) {
        return new ResolvedItem(number, resolved(cfop, supplierCfop),
                new XmlItem(number, supplierCfop, amounts, d("0.00"), d(icms), d("0.00"), null));
    }

    /** CT-DOM-01: one item, vProd 1.000,00, vIPI 50,00, vNF 1.050,00. */
    @Test
    void aNoteWithOneCfopIsOneBlockWithTheNoteTotals() {
        ItemAmounts amounts = new ItemAmounts(d("1000.00"), null, null, null, null, d("50.00"), null, null);
        Grouping grouping = EntryBlocks.group(List.of(item(1, "2124", "6124", amounts, "12")),
                new NoteTotals(d("1050.00"), amounts), cfop -> "30");
        assertThat(grouping.blocks()).hasSize(1);
        Block block = grouping.blocks().getFirst();
        assertThat(block.cfop()).isEqualTo("2124");
        assertThat(block.accumulatorCode()).isEqualTo("30");
        assertThat(block.accountingValue()).isEqualByComparingTo("1050.00");
        assertThat(block.amounts().ipi()).isEqualByComparingTo("50.00");
        assertThat(block.supplierCfop()).isEqualTo("6124");
        assertThat(grouping.memories().getFirst().method()).isEqualTo(EntryBlocks.METHOD_NOTE_TOTAL);
        assertThat(grouping.memories().getFirst().warning()).isNull();
    }

    /** CT-DOM-11: KIT-01 -> 2124 (1.000,00 + IPI 50,00) and LUVA-01 -> 2556 (500,00); vNF 1.550,00. */
    @Test
    void aNoteWithTwoCfopsIsSplitAndTheValuesSumToTheNoteTotal() {
        ItemAmounts kit = new ItemAmounts(d("1000.00"), null, null, null, null, d("50.00"), null, null);
        ItemAmounts luva = new ItemAmounts(d("500.00"), null, null, null, null, null, null, null);
        Grouping grouping = EntryBlocks.group(
                List.of(item(2, "2556", "6102", luva, "12"), item(1, "2124", "6124", kit, "12")),
                new NoteTotals(d("1550.00"), kit.plus(luva)), cfop -> null);
        assertThat(grouping.blocks()).extracting(Block::cfop).containsExactly("2124", "2556");
        assertThat(grouping.blocks().get(0).accountingValue()).isEqualByComparingTo("1050.00");
        assertThat(grouping.blocks().get(1).accountingValue()).isEqualByComparingTo("500.00");
        assertThat(grouping.blocks().get(0).amounts().ipi()).isEqualByComparingTo("50.00");
        assertThat(grouping.memories()).allSatisfy(memory -> {
            assertThat(memory.method()).isEqualTo(EntryBlocks.METHOD_FORMULA);
            assertThat(memory.difference()).isEqualByComparingTo("0");
            assertThat(memory.warning()).isNull();
        });
    }

    /** CT-DOM-12: freight of 30,00 on LUVA-01 -> 2556 with 530,00; the sum is 1.580,00. */
    @Test
    void freightEntersTheAccountingValueOfItsCfop() {
        ItemAmounts kit = new ItemAmounts(d("1000.00"), null, null, null, null, d("50.00"), null, null);
        ItemAmounts luva = new ItemAmounts(d("500.00"), null, d("30.00"), null, null, null, null, null);
        Grouping grouping = EntryBlocks.group(List.of(item(1, "2124", "6124", kit, "12"), item(2, "2556", "6102", luva, "12")),
                new NoteTotals(d("1580.00"), kit.plus(luva)), cfop -> null);
        assertThat(grouping.blocks().get(1).accountingValue()).isEqualByComparingTo("530.00");
        assertThat(grouping.blocks().get(1).amounts().freight()).isEqualByComparingTo("30.00");
        assertThat(grouping.blocks().stream().map(Block::accountingValue).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("1580.00");
    }

    @Test
    void theFormulaIsProductsMinusDiscountPlusFreightInsuranceOtherIpiStAndFcpSt() {
        ItemAmounts amounts = new ItemAmounts(d("100.00"), d("10.00"), d("5.00"), d("2.00"), d("1.50"), d("4.00"), d("7.00"), d("0.50"));
        assertThat(amounts.accountingValue()).isEqualByComparingTo("110.00");
    }

    @Test
    void aDifferenceFromTheNoteTotalIsAWarningAndNeverFixed() {
        ItemAmounts a = new ItemAmounts(d("1000.00"), null, null, null, null, null, null, null);
        ItemAmounts b = new ItemAmounts(d("500.00"), null, null, null, null, null, null, null);
        Grouping grouping = EntryBlocks.group(List.of(item(1, "2124", "6124", a, "12"), item(2, "2556", "6102", b, "12")),
                new NoteTotals(d("1510.00"), a.plus(b)), cfop -> null);
        assertThat(grouping.memories()).allSatisfy(memory -> {
            assertThat(memory.warning()).isEqualTo(EntryBlocks.DIFFERENCE_WARNING);
            assertThat(memory.difference()).isEqualByComparingTo("-10.00");
        });
        assertThat(grouping.blocks().get(0).accountingValue()).isEqualByComparingTo("1000.00");
    }

    @Test
    void theIcmsHasOneLinePerRateAndNoLineWhenThereIsNoIcms() {
        ItemAmounts amounts = new ItemAmounts(d("100.00"), null, null, null, null, null, null, null);
        ResolvedItem first = new ResolvedItem(1, resolved("1102", "5102"),
                new XmlItem(1, "5102", amounts, d("100.00"), d("12.00"), d("12.00"), null));
        ResolvedItem second = new ResolvedItem(2, resolved("1102", "5102"),
                new XmlItem(2, "5102", amounts, d("200.00"), d("17.00"), d("34.00"), null));
        ResolvedItem third = new ResolvedItem(3, resolved("1102", "5102"),
                new XmlItem(3, "5102", amounts, d("50.00"), d("12.00"), d("6.00"), null));
        ResolvedItem exempt = new ResolvedItem(4, resolved("1102", "5102"), new XmlItem(4, "5102", amounts, null, null, null, null));
        Block block = EntryBlocks.group(List.of(first, second, third, exempt), new NoteTotals(d("400.00"), amounts), cfop -> null)
                .blocks().getFirst();
        assertThat(block.icms()).hasSize(2);
        assertThat(block.icms().get(0).rate()).isEqualByComparingTo("12");
        assertThat(block.icms().get(0).base()).isEqualByComparingTo("150.00");
        assertThat(block.icms().get(0).amount()).isEqualByComparingTo("18.00");
        assertThat(block.icms().get(1).rate()).isEqualByComparingTo("17");
        assertThat(block.icms().get(1).amount()).isEqualByComparingTo("34.00");
        BlockMemory memory = EntryBlocks.group(List.of(exempt), new NoteTotals(d("100.00"), amounts), cfop -> null).memories().getFirst();
        assertThat(memory.cfop()).isEqualTo("1102");
        assertThat(EntryBlocks.group(List.of(exempt), new NoteTotals(d("100.00"), amounts), cfop -> null).blocks().getFirst().icms())
                .isEmpty();
    }
}
