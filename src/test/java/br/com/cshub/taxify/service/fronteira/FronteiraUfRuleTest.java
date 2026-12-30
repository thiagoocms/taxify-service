package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsTotals;
import br.com.cshub.taxify.domain.fronteira.FronteiraRule;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs;
import br.com.cshub.taxify.enumerated.FronteiraRuleKind;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.service.fronteira.FronteiraCalculator.Context;
import br.com.cshub.taxify.service.fronteira.FronteiraCalculator.ItemResult;
import br.com.cshub.taxify.support.TestNotes;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The supplier's UF as a criterion of a Fronteira rule (spec 2026-12-30, CT-01 to CT-08, CT-13). Fictitious data; 1.000,00 item to PE. */
class FronteiraUfRuleTest {

    private static FronteiraRule interna(String ncm, String cfops, String ufs, String rate, LocalDateTime created) {
        FronteiraRule rule = new FronteiraRule();
        rule.setId(UUID.randomUUID());
        rule.setKind(FronteiraRuleKind.ALIQUOTA_INTERNA);
        rule.setEnabled(true);
        rule.setNcm(ncm);
        rule.setCfops(cfops);
        rule.setUfs(ufs);
        rule.setRate(new BigDecimal(rate));
        rule.setReviewedAt(LocalDateTime.now());
        ReflectionTestUtils.setField(rule, "createdDate", created);
        rule.setCompany(TestNotes.company(TestNotes.COMPANY_CNPJ));
        return rule;
    }

    private static FronteiraRule modal() {
        FronteiraRule rule = interna(null, null, null, "20.5", null);
        rule.setCompany(null);
        return rule;
    }

    private static GoodsInvoice note(String uf, String credit) {
        GoodsInvoice document = TestNotes.note(TestNotes.company(TestNotes.COMPANY_CNPJ)).issuer("11222333000181", null)
                .issuerUf(uf).recipientUf("PE").issuedAt(LocalDateTime.of(2026, 12, 3, 10, 0)).build();
        document.setGoodsTotals(new GoodsTotals(null, null, null, null, null, null, null, new BigDecimal("1000.00"), null, null,
                null, null, null, null, null, null, null));
        FiscalDocumentItem item = TestNotes.item(1).code("A-100").ncm("85044010").cfop("6102").total("1000.00")
                .icms(null, null, "7", credit).build();
        TestNotes.taxDetail(item, null, null, "0", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        document.addItem(item);
        return document;
    }

    private static ItemResult calc(GoodsInvoice document, FronteiraRule... rules) {
        List<FronteiraRule> all = new ArrayList<>(List.of(modal()));
        all.addAll(List.of(rules));
        return FronteiraCalculator.item(document, document.getItems().get(0), new Context(all, false, null));
    }

    /** CT-01. */
    @Test
    void withoutAnyUfRuleNothingChanges() {
        ItemResult r = calc(note("MG", "70.00"));
        assertThat(r.value()).isEqualByComparingTo("135.00");
        assertThat(r.memoria()).noneSatisfy(l -> assertThat(l).contains("Regra por UF"));
    }

    /** CT-02. */
    @Test
    void ruleForMgCalculatesTheMgItemAndSaysSo() {
        ItemResult r = calc(note("MG", "70.00"), interna("8504", null, "MG", "18", null));
        assertThat(r.value()).isEqualByComparingTo("110.00");
        assertThat(r.memoria()).anySatisfy(l -> assertThat(l).contains("Regra por UF: o fornecedor é de MG; a regra vale para MG"));
        assertThat(r.memoria()).anySatisfy(l -> assertThat(l).contains("(NCM 8504, UF MG, desta empresa)"));
    }

    /** CT-03. */
    @Test
    void ruleForMgDoesNotValidForBa() {
        ItemResult r = calc(note("BA", "120.00"), interna("8504", null, "MG", "18", null));
        assertThat(r.value()).isEqualByComparingTo("85.00");
        assertThat(r.memoria()).noneSatisfy(l -> assertThat(l).contains("Regra por UF"));
    }

    /** CT-04: UF 3 on top of the NCM rule. */
    @Test
    void theRuleWithUfBeatsTheSameNcmWithoutOne() {
        FronteiraRule x = interna("8504", null, null, "19", null);
        FronteiraRule a = interna("8504", null, "MG", "18", null);
        assertThat(FronteiraCalculator.specificity(x)).isEqualTo(15);
        assertThat(FronteiraCalculator.specificity(a)).isEqualTo(18);
        assertThat(calc(note("MG", "70.00"), x, a).value()).isEqualByComparingTo("110.00");
        assertThat(calc(note("BA", "120.00"), x, a).value()).isEqualByComparingTo("70.00");
    }

    /** CT-05: any NCM still wins (3 + 1 < 12). */
    @Test
    void aRuleOnlyForUfLosesToAnyNcmRule() {
        FronteiraRule x = interna("8504", null, null, "19", null);
        FronteiraRule z = interna(null, null, "MG", "17", null);
        assertThat(FronteiraCalculator.specificity(z)).isEqualTo(4);
        assertThat(calc(note("MG", "70.00"), x, z).value()).isEqualByComparingTo("120.00");
    }

    /** CT-06: CFOP (5) beats UF (3). */
    @Test
    void cfopBeatsUf() {
        FronteiraRule a = interna("8504", null, "MG", "18", null);
        FronteiraRule c = interna("8504", "2102", null, "16", null);
        assertThat(FronteiraCalculator.specificity(c)).isEqualTo(20);
        assertThat(calc(note("MG", "70.00"), a, c).value()).isEqualByComparingTo("90.00");
        FronteiraRule both = interna("8504", "2102", "MG", "15", null);
        assertThat(FronteiraCalculator.specificity(both)).isEqualTo(23);
    }

    /** A bigger list weighs the same (any size of list). */
    @Test
    void theWeightIsTheSameWhateverTheSizeOfTheList() {
        assertThat(FronteiraCalculator.specificity(interna("8504", null, "BA,MG,RN,SP", "18", null))).isEqualTo(18);
    }

    /** CT-07 (FR-UF-02). */
    @Test
    void aNoteWithoutUfNeverMatchesARuleWithUf() {
        ItemResult r = calc(note(null, "70.00"), interna("8504", null, "MG", "18", null));
        assertThat(r.value()).isEqualByComparingTo("135.00");
    }

    /** FR-UF-21: or between the UFs; the lowercase of the XML is read as the upper case. */
    @Test
    void orBetweenTheUfs() {
        FronteiraRule rule = interna("8504", null, "MG,RN", "18", null);
        for (String[] c : new String[][]{{"MG", "true"}, {"rn", "true"}, {" mg ", "true"}, {"BA", "false"}}) {
            GoodsInvoice d = note(c[0], "70.00");
            FiscalDocumentItem i = d.getItems().get(0);
            assertThat(FronteiraCalculator.matchesCriteria(rule, d, i, FronteiraCalculator.entryCfop(d, i, null), false))
                    .as(c[0]).isEqualTo(Boolean.parseBoolean(c[1]));
        }
    }

    @Test
    void scopeTextAndRoundTrip() {
        assertThat(FronteiraCalculator.ufScope(List.of("MG", "RN"))).isEqualTo("UF MG, RN");
        assertThat(FronteiraCalculator.ufScope(List.of("BA", "MG", "RN", "SP", "SC"))).isEqualTo("UF BA, MG, RN +2");
        FronteiraRule rule = new FronteiraRule();
        assertThat(rule.getUfList()).isEmpty();
        rule.setUfs("MG,RN");
        assertThat(rule.getUfList()).containsExactly("MG", "RN");
    }

    // ---- validation (CT-08, CT-13)

    private static FronteiraRuleService service() {
        MessageService messages = Mockito.mock(MessageService.class);
        Mockito.when(messages.getMessage(Mockito.anyString(), Mockito.<String>any()))
                .thenAnswer(a -> a.getArgument(1, String.class));
        return new FronteiraRuleService(null, null, messages, null, null);
    }

    @Test
    void ct08Normalization() {
        FronteiraRuleService s = service();
        assertThat(s.ufs(List.of("mg", "MG", " rn "))).isEqualTo("MG,RN");
        assertThat(s.ufs(List.of())).isNull();
        assertThat(s.ufs(null)).isNull();
        assertThatThrownBy(() -> s.ufs(List.of("XX"))).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("UF XX inválida - use a sigla do estado (ex.: MG).");
        assertThat(s.ufs(new ArrayList<>(br.com.cshub.taxify.domain.fiscaldocument.UfFilter.VALID)).length()).isEqualTo(80);
    }

    private static FronteiraRuleDTOs.RuleInput aggregation(String region, List<String> ufs) {
        return new FronteiraRuleDTOs.RuleInput(null, FronteiraRuleKind.AGREGACAO, null, "2203", null, null, null, null, ufs, null,
                null, null, new BigDecimal("20"), region, null, null, null, null, null, null, null);
    }

    /** CT-13: the UF has to be of the origin region; saved through the same apply as an update. */
    @Test
    void ct13UfOutsideTheRegionIsRefused() {
        FronteiraRuleService s = service();
        FronteiraRule rule = new FronteiraRule();
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(s, "apply", rule, aggregation("SUL_SUDESTE", List.of("BA"))))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("a UF BA não é da região de origem escolhida (Sul/Sudeste).");
        ReflectionTestUtils.invokeMethod(s, "apply", rule, aggregation("SUL_SUDESTE", List.of("MG", "SP")));
        assertThat(rule.getUfs()).isEqualTo("MG,SP");
        ReflectionTestUtils.invokeMethod(s, "apply", rule, aggregation("DEMAIS", List.of("RN")));
        assertThat(rule.getUfs()).isEqualTo("RN");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(s, "apply", rule, aggregation("DEMAIS", List.of("RN", "MG"))))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("a UF MG não é da região de origem escolhida (demais regiões).");
        ReflectionTestUtils.invokeMethod(s, "apply", rule, aggregation("SUL_SUDESTE", null));
        assertThat(rule.getUfs()).isNull();
    }
}
