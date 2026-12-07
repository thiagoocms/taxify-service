package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.AccumulatorTable;
import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.enumerated.ReviewStatus;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedNote;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Why a note stays out of the Domínio file, in the order of DOM-RN-04 (CA-DOM-05 to 08, 10; CT-DOM-05 to 10). Fictitious data. */
class NoteEvaluatorTest {

    private static final String F1 = "11444777000161";
    private static final AccumulatorTable ACC = new AccumulatorTable(Map.of(), Map.of("1556", "12", "2124", "30"));

    private static ProductFiscalRule rule(String code, String cfop) {
        ProductFiscalRule rule = new ProductFiscalRule(UUID.randomUUID());
        rule.setProductCode(code);
        rule.setCorrectCfop(cfop);
        return rule;
    }

    private static NoteRow note(FiscalDocumentStatus status, CompanyDocumentRole role, ReviewStatus review, String idDest,
                                String path, LocalDateTime purged) {
        return new NoteRow(UUID.randomUUID(), "9001", "1", LocalDateTime.of(2026, 11, 20, 10, 0), "k", status, role, review, F1,
                path, purged, new BigDecimal("100.00"), idDest);
    }

    private static NoteRow plain() {
        return note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.PENDING, "2", "xml/a.xml", null);
    }

    private static ItemRow item(NoteRow note, int number, String code) {
        return new ItemRow(note.id(), number, code, "desc", "6124", new BigDecimal("100.00"));
    }

    private static EvaluatedNote evaluate(NoteRow note, List<ItemRow> items, ProductRules rules, boolean includeDivergent) {
        return NoteEvaluator.evaluate(note, items, rules, ACC, includeDivergent, true);
    }

    @Test
    void aNoteWithEveryItemResolvedGoes() {
        NoteRow note = plain();
        EvaluatedNote result = evaluate(note, List.of(item(note, 1, "KIT-01")), ProductRules.of(List.of(rule("KIT-01", "2124"))), false);
        assertThat(result.exportable()).isTrue();
        assertThat(result.cfops()).containsExactly("2124");
    }

    @Test
    void anItemWithoutRuleKeepsTheWholeNoteOut() {
        NoteRow note = plain();
        EvaluatedNote result = evaluate(note, List.of(item(note, 1, "KIT-01"), item(note, 2, "PARAF-8")),
                ProductRules.of(List.of(rule("KIT-01", "2124"))), false);
        assertThat(result.reason()).isEqualTo(ExclusionReason.SEM_REGRA);
        assertThat(result.exportable()).isFalse();
    }

    @Test
    void aRuleWithAnExitCfopIsRegraInvalida() {
        NoteRow note = plain();
        EvaluatedNote result = evaluate(note, List.of(item(note, 1, "CABO-01")), ProductRules.of(List.of(rule("CABO-01", "5102"))), false);
        assertThat(result.reason()).isEqualTo(ExclusionReason.REGRA_INVALIDA);
    }

    @Test
    void semRegraWinsOverRegraInvalidaWhenBothHappen() {
        NoteRow note = plain();
        EvaluatedNote result = evaluate(note, List.of(item(note, 1, "CABO-01"), item(note, 2, "NOVO-01")),
                ProductRules.of(List.of(rule("CABO-01", "5102"))), false);
        assertThat(result.reason()).isEqualTo(ExclusionReason.SEM_REGRA);
    }

    @Test
    void theOrderOfThePrecedenceIsCanceledOwnSummaryNoXmlDivergent() {
        ProductRules rules = ProductRules.none();
        NoteRow canceled = note(FiscalDocumentStatus.CANCELED, CompanyDocumentRole.ISSUER, ReviewStatus.DIVERGENT, null, null, null);
        assertThat(evaluate(canceled, List.of(), rules, false).reason()).isEqualTo(ExclusionReason.CANCELADA);
        NoteRow own = note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.ISSUER, ReviewStatus.DIVERGENT, null, null, null);
        assertThat(evaluate(own, List.of(), rules, false).reason()).isEqualTo(ExclusionReason.EMISSAO_PROPRIA);
        NoteRow summary = note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.DIVERGENT, null, null, null);
        assertThat(evaluate(summary, List.of(), rules, false).reason()).isEqualTo(ExclusionReason.RESUMO_SEM_XML_COMPLETO);
        NoteRow purged = note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.DIVERGENT, "2", "x.xml",
                LocalDateTime.of(2026, 12, 1, 0, 0));
        assertThat(evaluate(purged, List.of(item(purged, 1, "A")), rules, false).reason()).isEqualTo(ExclusionReason.SEM_XML);
        NoteRow noPath = note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.DIVERGENT, "2", " ", null);
        assertThat(evaluate(noPath, List.of(item(noPath, 1, "A")), rules, false).reason()).isEqualTo(ExclusionReason.SEM_XML);
        NoteRow divergent = note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.DIVERGENT, "2", "x.xml", null);
        assertThat(evaluate(divergent, List.of(item(divergent, 1, "A")), rules, false).reason()).isEqualTo(ExclusionReason.DIVERGENTE);
    }

    /** CA-DOM-08. */
    @Test
    void aDivergentNoteGoesOnlyWhenTheOptionIsOn() {
        NoteRow divergent = note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.DIVERGENT, "2", "x.xml", null);
        ProductRules rules = ProductRules.of(List.of(rule("KIT-01", "2124")));
        assertThat(evaluate(divergent, List.of(item(divergent, 1, "KIT-01")), rules, false).reason()).isEqualTo(ExclusionReason.DIVERGENTE);
        assertThat(evaluate(divergent, List.of(item(divergent, 1, "KIT-01")), rules, true).exportable()).isTrue();
        NoteRow reviewed = note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.REVIEWED, "2", "x.xml", null);
        assertThat(evaluate(reviewed, List.of(item(reviewed, 1, "KIT-01")), rules, false).exportable()).isTrue();
    }

    @Test
    void aCfopWithoutAccumulatorIsSemAcumuladorUnlessTheKeyDoesNotRequireIt() {
        NoteRow note = plain();
        ProductRules rules = ProductRules.of(List.of(rule("LUVA-01", "1556"), rule("OUTRO", "1102")));
        // 2556 (idDest 2) has no accumulator in ACC
        assertThat(evaluate(note, List.of(item(note, 1, "LUVA-01")), rules, false).reason()).isEqualTo(ExclusionReason.SEM_ACUMULADOR);
        assertThat(NoteEvaluator.evaluate(note, List.of(item(note, 1, "LUVA-01")), rules, ACC, false, false).exportable()).isTrue();
        // with the company's own accumulator the same CFOP goes
        AccumulatorTable own = new AccumulatorTable(Map.of("2556", "15"), Map.of());
        assertThat(NoteEvaluator.evaluate(note, List.of(item(note, 1, "LUVA-01")), rules, own, false, true).exportable()).isTrue();
    }

    @Test
    void aNoteWithAMissingIdDestIsSemIdDest() {
        NoteRow note = note(FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.PENDING, null, "x.xml", null);
        EvaluatedNote result = evaluate(note, List.of(item(note, 1, "KIT-01")), ProductRules.of(List.of(rule("KIT-01", "2124"))), false);
        assertThat(result.reason()).isEqualTo(ExclusionReason.SEM_IDDEST);
    }

    @Test
    void aNoteWithTwoCfopsGoesWithBoth() {
        NoteRow note = plain();
        ProductRules rules = ProductRules.of(List.of(rule("KIT-01", "2124"), rule("LUVA-01", "1556")));
        EvaluatedNote result = evaluate(note, List.of(item(note, 1, "KIT-01"), item(note, 2, "LUVA-01")),
                ProductRules.of(List.of(rule("KIT-01", "2124"), rule("LUVA-01", "1556"))), false);
        assertThat(result.reason()).isEqualTo(ExclusionReason.SEM_ACUMULADOR); // 2556 has none
        AccumulatorTable both = new AccumulatorTable(Map.of(), Map.of("2124", "30", "2556", "12"));
        assertThat(NoteEvaluator.evaluate(note, List.of(item(note, 1, "KIT-01"), item(note, 2, "LUVA-01")), rules, both, false, true)
                .cfops()).containsExactly("2124", "2556");
    }
}
