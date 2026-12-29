package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsTotals;
import br.com.cshub.taxify.domain.fronteira.FronteiraRule;
import br.com.cshub.taxify.enumerated.FronteiraRuleKind;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.service.fronteira.FronteiraCalculator.Context;
import br.com.cshub.taxify.service.fronteira.FronteiraCalculator.ItemResult;
import br.com.cshub.taxify.service.fronteira.FronteiraCalculator.Treatment;
import br.com.cshub.taxify.support.TestNotes;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The CFOP as a criterion of a Fronteira rule (spec 2026-12-28, CT-01 to CT-14). Fictitious data; MG to PE, 7%. */
class FronteiraCfopRuleTest {

    private static FronteiraRule interna(String ncm, String cfops, String rate, boolean company, LocalDateTime created) {
        FronteiraRule rule = new FronteiraRule();
        rule.setId(UUID.randomUUID());
        rule.setKind(FronteiraRuleKind.ALIQUOTA_INTERNA);
        rule.setEnabled(true);
        rule.setNcm(ncm);
        rule.setCfops(cfops);
        rule.setRate(new BigDecimal(rate));
        rule.setReviewedAt(LocalDateTime.now());
        ReflectionTestUtils.setField(rule, "createdDate", created);
        if (company) {
            rule.setCompany(TestNotes.company(TestNotes.COMPANY_CNPJ));
        }
        return rule;
    }

    private static FronteiraRule modal() {
        return interna(null, null, "20.5", false, null);
    }

    private static GoodsInvoice note(LocalDateTime issued) {
        GoodsInvoice document = TestNotes.note(TestNotes.company(TestNotes.COMPANY_CNPJ)).issuer("11222333000181", null)
                .issuerUf("MG").recipientUf("PE").issuedAt(issued).build();
        document.setGoodsTotals(new GoodsTotals(null, null, null, null, null, null, null, new BigDecimal("1000.00"), null, null,
                null, null, null, null, null, null, null));
        return document;
    }

    private static FiscalDocumentItem item(GoodsInvoice document, String ncm, String cfop) {
        FiscalDocumentItem item = TestNotes.item(document.getItems().size() + 1).code("A-100").ncm(ncm).cfop(cfop).total("1000.00")
                .icms(null, null, "7", "70.00").build();
        TestNotes.taxDetail(item, null, null, "0", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        document.addItem(item);
        return item;
    }

    private static ItemResult calc(GoodsInvoice document, FiscalDocumentItem item, FronteiraRule... rules) {
        List<FronteiraRule> all = new ArrayList<>(List.of(modal()));
        all.addAll(List.of(rules));
        return FronteiraCalculator.item(document, item, new Context(all, false, null));
    }

    private static GoodsInvoice doc() {
        return note(LocalDateTime.of(2026, 12, 3, 10, 0));
    }

    @Test
    void ct01RuleForTheEntryCfopOfTheSupplierMirror() {
        GoodsInvoice d = doc();
        FiscalDocumentItem i = item(d, "85044010", "6102");
        ItemResult r = calc(d, i, interna("8504", "2102", "18", true, null));
        assertThat(r.treatment()).isEqualTo(Treatment.SEM_ENCERRAMENTO);
        assertThat(r.value()).isEqualByComparingTo("110.00");
        assertThat(r.memoria()).anySatisfy(l -> assertThat(l).contains(
                "Regra por CFOP: o item tem fornecedor 6102, efetivo 6102, entrada 2102; a regra vale para 2102; casou com 2102"));
        assertThat(r.memoria()).anySatisfy(l -> assertThat(l).contains("NCM 8504, CFOP 2102, desta empresa"));
    }

    @Test
    void ct02OtherCfopDoesNotMatch() {
        GoodsInvoice d = doc();
        ItemResult r = calc(d, item(d, "85044010", "6101"), interna("8504", "2102", "18", true, null));
        assertThat(r.value()).isEqualByComparingTo("135.00");
        assertThat(r.memoria()).noneSatisfy(l -> assertThat(l).contains("Regra por CFOP"));
    }

    @Test
    void ct03MatchesTheSupplierCfop() {
        GoodsInvoice d = doc();
        ItemResult r = calc(d, item(d, "85044010", "6102"), interna("8504", "6102", "18", true, null));
        assertThat(r.value()).isEqualByComparingTo("110.00");
    }

    /** CT-04 at the rule level only: the note is not marked rectified, so the effective CFOP matches the rule but doesn't decide the treatment. */
    @Test
    void ct04EffectiveCfopMatchesTheRuleOnAnUnmarkedNote() {
        GoodsInvoice d = doc();
        FiscalDocumentItem i = item(d, "85044010", "6102");
        ReflectionTestUtils.setField(i, "effectiveCfop", "2910");
        ItemResult r = calc(d, i, interna("8504", "2910", "18", true, null));
        assertThat(r.value()).isEqualByComparingTo("110.00");
        assertThat(r.treatment()).isEqualTo(Treatment.SEM_ENCERRAMENTO);
        assertThat(r.memoria()).anySatisfy(l -> assertThat(l).contains("fornecedor 6102, efetivo 2910, entrada 2102"));
    }

    @Test
    void ct05CfopBeatsTheSameNcmWithout() {
        FronteiraRule x = interna("8504", null, "18", false, LocalDateTime.of(2026, 12, 1, 0, 0));
        FronteiraRule y = interna("8504", "2102", "12", true, LocalDateTime.of(2026, 12, 1, 0, 0));
        GoodsInvoice d = doc();
        assertThat(calc(d, item(d, "85044010", "6102"), x, y).value()).isEqualByComparingTo("50.00");
        GoodsInvoice d2 = doc();
        assertThat(calc(d2, item(d2, "85044010", "6101"), x, y).value()).isEqualByComparingTo("110.00");
        assertThat(FronteiraCalculator.specificity(x)).isEqualTo(14);
        assertThat(FronteiraCalculator.specificity(y)).isEqualTo(20);
    }

    @Test
    void ct06NcmBeatsCfopOnly() {
        FronteiraRule x = interna("8504", null, "18", false, null);
        FronteiraRule z = interna(null, "2102", "17", true, null);
        GoodsInvoice d = doc();
        assertThat(calc(d, item(d, "85044010", "6102"), x, z).value()).isEqualByComparingTo("110.00");
        GoodsInvoice d2 = doc();
        assertThat(calc(d2, item(d2, "30049099", "6102"), x, z).value()).isEqualByComparingTo("100.00");
        assertThat(FronteiraCalculator.specificity(z)).isEqualTo(6);
    }

    @Test
    void ct07OrBetweenTheCfops() {
        FronteiraRule rule = interna("8504", "2102,2910", "18", true, null);
        for (String[] c : new String[][]{{"6102", "true"}, {"6910", "true"}, {"6101", "false"}}) {
            GoodsInvoice d = doc();
            FiscalDocumentItem i = item(d, "85044010", c[0]);
            assertThat(FronteiraCalculator.matchesCriteria(rule, d, i, FronteiraCalculator.entryCfop(d, i, null), false))
                    .as(c[0]).isEqualTo(Boolean.parseBoolean(c[1]));
        }
    }

    @Test
    void ct08TieGoesToTheNewest() {
        FronteiraRule a = interna("8504", "2102", "18", true, LocalDateTime.of(2026, 12, 1, 0, 0));
        FronteiraRule b = interna("8504", "2102", "19", true, LocalDateTime.of(2026, 12, 2, 0, 0));
        GoodsInvoice d = doc();
        assertThat(calc(d, item(d, "85044010", "6102"), a, b).value()).isEqualByComparingTo("120.00");
    }

    @Test
    void ct10ItemWithoutCfopNeverMatches() {
        GoodsInvoice d = doc();
        ItemResult r = calc(d, item(d, "85044010", null), interna("8504", "2102", "18", true, null));
        assertThat(r.value()).isEqualByComparingTo("135.00");
    }

    @Test
    void ct11ValidityUsesTheIssueDay() {
        FronteiraRule rule = interna("8504", "2102", "18", true, null);
        rule.setValidUntil(LocalDate.of(2026, 12, 15));
        GoodsInvoice on = note(LocalDateTime.of(2026, 12, 15, 23, 0));
        GoodsInvoice after = note(LocalDateTime.of(2026, 12, 16, 0, 5));
        assertThat(calc(on, item(on, "85044010", "6102"), rule).value()).isEqualByComparingTo("110.00");
        assertThat(calc(after, item(after, "85044010", "6102"), rule).value()).isEqualByComparingTo("135.00");
    }

    @Test
    void ct12RuleWithoutCfopCalculatesAsBefore() {
        GoodsInvoice d = doc();
        ItemResult r = calc(d, item(d, "85044010", "6102"), interna("8504", null, "18", true, null));
        assertThat(r.value()).isEqualByComparingTo("110.00");
        assertThat(r.memoria()).noneSatisfy(l -> assertThat(l).contains("Regra por CFOP"));
        assertThat(r.memoria()).anySatisfy(l -> assertThat(l).contains("(NCM 8504, desta empresa)"));
        GoodsInvoice d2 = doc();
        assertThat(calc(d2, item(d2, "85044010", "6102")).value()).isEqualByComparingTo("135.00");
    }

    @Test
    void ct14ReturnIsNeverChangedByACfopRule() {
        GoodsInvoice d = doc();
        FiscalDocumentItem i = item(d, "85044010", "6202");
        FronteiraRule formula = interna("8504", "2202", "18", true, null);
        formula.setKind(FronteiraRuleKind.FORMULA);
        formula.setFormula("partida");
        ItemResult r = calc(d, i, formula);
        assertThat(r.treatment()).isEqualTo(Treatment.SEM_ANTECIPACAO);
        assertThat(r.value()).isEqualByComparingTo("0");
        assertThat(r.rulesUsed()).doesNotContain(formula.getId());
    }

    // ---- P-01 (Entrega C): the rectified note's effective CFOP decides the treatment

    private static FiscalDocumentItem rectified(GoodsInvoice d, String supplierCfop, String effective) {
        d.setRectifiedFilePath("rect/exemplo.xml");
        FiscalDocumentItem i = item(d, "85044010", supplierCfop);
        ReflectionTestUtils.setField(i, "effectiveCfop", effective);
        return i;
    }

    @Test
    void rectifiedNoteChangesToUsoConsumoByTheEffectiveCfop() {
        GoodsInvoice d = doc();
        ItemResult r = calc(d, rectified(d, "6102", "2556"));
        assertThat(r.treatment()).isEqualTo(Treatment.USO_CONSUMO);
        assertThat(r.value()).isEqualByComparingTo("135.00");
        assertThat(r.memoria()).anySatisfy(l -> assertThat(l).contains("CFOP de entrada 2556, do CFOP efetivo da nota retificada 2556 (o fornecedor emitiu 6102)"));
    }

    @Test
    void rectifiedNoteToReturnHasNoAntecipacao() {
        GoodsInvoice d = doc();
        ItemResult r = calc(d, rectified(d, "6102", "6202"));
        assertThat(r.treatment()).isEqualTo(Treatment.SEM_ANTECIPACAO);
        assertThat(r.value()).isEqualByComparingTo("0");
    }

    @Test
    void rectifiedNoteWithTheSameCfopCalculatesAsBefore() {
        GoodsInvoice d = doc();
        ItemResult r = calc(d, rectified(d, "6102", "6102"));
        assertThat(r.treatment()).isEqualTo(Treatment.SEM_ENCERRAMENTO);
        assertThat(r.memoria()).noneSatisfy(l -> assertThat(l).contains("efetivo da nota retificada"));
    }

    @Test
    void unrectifiedNoteIgnoresTheEffectiveCfop() {
        GoodsInvoice d = doc();
        FiscalDocumentItem i = item(d, "85044010", "6102");
        ReflectionTestUtils.setField(i, "effectiveCfop", "2556");
        assertThat(calc(d, i).treatment()).isEqualTo(Treatment.SEM_ENCERRAMENTO);
    }

    /** Reviewer's case: the "only one there is" shortcut counts the rules in force, not the ones the item's NCM matches. */
    @Test
    void onlyOneCargaShortcutIgnoresTheItemsCriteria() {
        FronteiraRule a = interna(null, null, "5", false, null);
        a.setKind(FronteiraRuleKind.SIMPLES_PERCENTUAL);
        a.setDescription("Credenciamento A");
        a.setPercentage(new BigDecimal("5"));
        FronteiraRule b = interna("2203", null, "5", false, null);
        b.setKind(FronteiraRuleKind.SIMPLES_PERCENTUAL);
        b.setDescription("Credenciamento B");
        b.setPercentage(new BigDecimal("6"));
        GoodsInvoice d = doc();
        ItemResult r = FronteiraCalculator.item(d, item(d, "85044010", "6102"), new Context(List.of(modal(), a, b), true, null));
        assertThat(r.treatment()).isEqualTo(Treatment.SEM_REGRA);
    }

    // ---- validation (CT-09)

    private static FronteiraRuleService service() {
        MessageService messages = Mockito.mock(MessageService.class);
        Mockito.when(messages.getMessage(Mockito.anyString(), Mockito.<String>any()))
                .thenAnswer(a -> a.getArgument(1, String.class));
        return new FronteiraRuleService(null, null, messages, null, null);
    }

    @Test
    void ct09Normalization() {
        FronteiraRuleService s = service();
        assertThat(s.cfops(List.of("6.102", "6102"))).isEqualTo("6102");
        assertThat(s.cfops(List.of(" 2102 "))).isEqualTo("2102");
        assertThat(s.cfops(List.of("6102", "2.102", "6102"))).isEqualTo("2102,6102");
        assertThat(s.cfops(List.of())).isNull();
        assertThat(s.cfops(null)).isNull();
        assertThatThrownBy(() -> s.cfops(List.of("610"))).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("CFOP 610 inválido - use 4 dígitos (ex.: 6102).");
        List<String> many = IntStream.range(0, 21).mapToObj(n -> String.valueOf(2100 + n)).toList();
        assertThatThrownBy(() -> s.cfops(many)).isInstanceOf(BadRequestException.class).hasMessageContaining("até 20 CFOPs por regra.");
        assertThat(s.cfops(many.subList(0, 20)).length()).isEqualTo(99);
    }

    @Test
    void ruleCfopListRoundTrip() {
        FronteiraRule rule = new FronteiraRule();
        assertThat(rule.getCfopList()).isEmpty();
        rule.setCfops("2102,6102");
        assertThat(rule.getCfopList()).containsExactly("2102", "6102");
    }
}
