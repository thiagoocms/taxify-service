package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsTotals;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.domain.fiscaldocument.CfopFilter;
import br.com.cshub.taxify.domain.fronteira.FronteiraRule;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs;
import br.com.cshub.taxify.enumerated.FronteiraRuleKind;
import br.com.cshub.taxify.service.fronteira.FronteiraCalculator.Context;
import br.com.cshub.taxify.service.fronteira.FronteiraCalculator.ItemResult;
import br.com.cshub.taxify.support.TestNotes;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The CFOP shown for a rectified note (spec 2026-12-30, CT-01 to CT-05 and the filter of CT-07). Display only: fictitious data. */
class FronteiraCfopDisplayTest {

    private static final Context CONTEXT = new Context(List.of(modal()), false, null);

    private static FronteiraRule modal() {
        FronteiraRule rule = new FronteiraRule();
        rule.setId(UUID.randomUUID());
        rule.setKind(FronteiraRuleKind.ALIQUOTA_INTERNA);
        rule.setEnabled(true);
        rule.setRate(new BigDecimal("20.5"));
        rule.setReviewedAt(LocalDateTime.now());
        return rule;
    }

    private static GoodsInvoice note(boolean rectified) {
        GoodsInvoice document = TestNotes.note(TestNotes.company(TestNotes.COMPANY_CNPJ)).issuer("11222333000181", null)
                .issuerUf("MG").recipientUf("PE").issuedAt(LocalDateTime.of(2026, 12, 3, 10, 0)).build();
        document.setGoodsTotals(new GoodsTotals(null, null, null, null, null, null, null, new BigDecimal("1000.00"), null, null,
                null, null, null, null, null, null, null));
        if (rectified) {
            document.setRectifiedFilePath("rect/exemplo.xml");
        }
        return document;
    }

    private static FiscalDocumentItem item(GoodsInvoice document, String cfop, String effective) {
        FiscalDocumentItem item = TestNotes.item(document.getItems().size() + 1).code("A-100").ncm("85044010").cfop(cfop).total("1000.00")
                .icms(null, null, "7", "70.00").build();
        TestNotes.taxDetail(item, null, null, "0", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        document.addItem(item);
        ReflectionTestUtils.setField(item, "effectiveCfop", effective);
        return item;
    }

    @Test
    void ct01RectifiedItemShowsTheEffectiveCfopAndTheOtherDoesNot() {
        GoodsInvoice d = note(true);
        ItemResult changed = FronteiraCalculator.item(d, item(d, "6102", "2551"), CONTEXT);
        ItemResult same = FronteiraCalculator.item(d, item(d, "6102", "6102"), CONTEXT);
        assertThat(changed.cfopRetificado()).isTrue();
        assertThat(changed.cfopEfetivo()).isEqualTo("2551");
        assertThat(changed.cfopEntrada()).isEqualTo("2551");
        assertThat(changed.cfopOrigem()).isEqualTo(FronteiraCalculator.CfopSource.RECTIFIED);
        assertThat(changed.memoria()).anySatisfy(l -> assertThat(l).contains("CFOP de entrada 2551"));
        assertThat(same.cfopRetificado()).isFalse();
        assertThat(same.cfopEntrada()).isEqualTo("2102");
        assertThat(same.cfopOrigem()).isEqualTo(FronteiraCalculator.CfopSource.SUPPLIER);
    }

    @Test
    void ct02RectifiedNoteWithoutCfopChangeIsNotCfopRectified() {
        GoodsInvoice d = note(true);
        assertThat(FronteiraCalculator.item(d, item(d, "6102", "6102"), CONTEXT).cfopRetificado()).isFalse();
        assertThat(FronteiraCalculator.item(d, item(d, "6102", null), CONTEXT).cfopRetificado()).isFalse();
    }

    @Test
    void ct03ProductRuleCfopIsTheOriginAndCt04SupplierMirrorOtherwise() {
        ProductFiscalRule productRule = new ProductFiscalRule(UUID.randomUUID());
        productRule.setProductCode("A-100");
        productRule.setCorrectCfop("1556");
        Context withRule = new Context(List.of(modal()), false, null, ProductRules.of(List.of(productRule)));
        GoodsInvoice c = note(false);
        ItemResult viaRule = FronteiraCalculator.item(c, item(c, "6102", "6102"), withRule);
        assertThat(viaRule.cfopOrigem()).isEqualTo(FronteiraCalculator.CfopSource.PRODUCT_RULE);
        assertThat(viaRule.cfopEntrada()).isEqualTo("1556");
        assertThat(viaRule.cfopRetificado()).isFalse();
        assertThat(FronteiraCalculator.CfopSource.PRODUCT_RULE.label).isEqualTo("regra do produto");
        GoodsInvoice dd = note(false);
        ItemResult mirror = FronteiraCalculator.item(dd, item(dd, "6102", "6102"), CONTEXT);
        assertThat(mirror.cfopOrigem()).isEqualTo(FronteiraCalculator.CfopSource.SUPPLIER);
        assertThat(mirror.cfopEntrada()).isEqualTo("2102");
    }

    @Test
    void theTopFilterMatchesTheSupplierTheRectifiedAndTheEntryCfop() {
        GoodsInvoice a = note(true);
        GoodsInvoice dd = note(false);
        List<String> noteA = List.of("6102");
        FronteiraRuleDTOs.NoteCalc calcA = new FronteiraRuleDTOs.NoteCalc(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, true, false,
                List.of(toDto(FronteiraCalculator.item(a, item(a, "6102", "2551"), CONTEXT)),
                        toDto(FronteiraCalculator.item(a, item(a, "6102", "6102"), CONTEXT))));
        assertThat(FronteiraService.noteCfops(noteA, calcA)).containsExactlyInAnyOrder("6102", "2551", "2102");
        assertThat(CfopFilter.of(List.of("2551")).matchesAny(FronteiraService.noteCfops(noteA, calcA))).isTrue();
        assertThat(CfopFilter.of(List.of("2102")).matchesAny(FronteiraService.noteCfops(noteA, calcA))).isTrue();
        assertThat(CfopFilter.of(List.of("1556")).matchesAny(FronteiraService.noteCfops(noteA, calcA))).isFalse();
        FronteiraRuleDTOs.NoteCalc calcD = new FronteiraRuleDTOs.NoteCalc(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, true, false,
                List.of(toDto(FronteiraCalculator.item(dd, item(dd, "6102", "6102"), CONTEXT))));
        assertThat(CfopFilter.of(List.of("2551")).matchesAny(FronteiraService.noteCfops(noteA, calcD))).isFalse();
        assertThat(FronteiraService.noteCfops(noteA, null)).containsExactly("6102");
    }

    @Test
    void aMalformedEffectiveCfopIsNeitherRectifiedNorASwap() {
        GoodsInvoice d = note(true);
        ItemResult r = FronteiraCalculator.item(d, item(d, "6102", "255"), CONTEXT);
        assertThat(r.cfopRetificado()).isFalse();
        assertThat(r.cfopOrigem()).isEqualTo(FronteiraCalculator.CfopSource.SUPPLIER);
        assertThat(FronteiraCalculator.isCfopRectified(true, "6102", "255")).isFalse();
        assertThat(FronteiraCalculator.isCfopRectified(true, "6102", "2551")).isTrue();
        assertThat(FronteiraCalculator.isCfopRectified(false, "6102", "2551")).isFalse();
    }

    private static FronteiraRuleDTOs.ItemCalc toDto(ItemResult r) {
        return new FronteiraRuleDTOs.ItemCalc(r.numeroItem(), r.codigo(), r.descricao(), r.ncm(), r.cfop(), r.treatment().name(), "", r.partida(),
                r.value(), r.min(), r.max(), r.reviewed(), r.rulesUsed(), r.memoria(), r.semRegraMotivo(), r.variables(), r.cfopEfetivo(),
                r.cfopEntrada(), r.cfopOrigem().name(), r.cfopOrigem().label, r.cfopRetificado());
    }
}
