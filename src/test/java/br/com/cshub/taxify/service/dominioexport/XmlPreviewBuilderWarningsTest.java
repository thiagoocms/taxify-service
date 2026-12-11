package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.XmlWarning;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.enumerated.ReviewStatus;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.XmlNote;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The warnings of 4.3 (with the P-XES-02 decision), the order of the reasons and the summary (CT-XES-02, 16, 17). */
class XmlPreviewBuilderWarningsTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 3, 10, 0);
    private static final String SUPPLIER = "11444777000161";

    private static ProductFiscalRule rule(String code, String cfop, LocalDateTime changedAt) {
        ProductFiscalRule rule = new ProductFiscalRule(UUID.randomUUID());
        rule.setProductCode(code);
        rule.setCorrectCfop(cfop);
        ReflectionTestUtils.setField(rule, "lastModifiedDate", changedAt);
        return rule;
    }

    private static XmlNote note(String rectifiedPath, LocalDateTime checkedAt, ItemRow... items) {
        NoteRow row = new NoteRow(UUID.randomUUID(), "9101", "1", AT, "K", FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT,
                ReviewStatus.PENDING, SUPPLIER, "xml/o.xml", null, BigDecimal.TEN, "2", rectifiedPath, checkedAt, "Fornecedor Exemplo");
        return XmlNoteEvaluator.evaluate(row, List.of(items), false);
    }

    private static ItemRow item(String code, String supplier, String effective) {
        return new ItemRow(UUID.randomUUID(), 1, code, "Item", supplier, BigDecimal.TEN, effective);
    }

    @Test
    void theMirrorOfADifferentOperationWarnsAndTheDirectOneDoesNot() {
        XmlNote different = note("r", AT, item("PARAF-8", "6102", "2556"));
        XmlNote direct = note("r", AT, item("KIT-01", "6124", "2124"));
        List<XmlWarning> warnings = XmlPreviewBuilder.warnings(List.of(different, direct), ProductRules.none());
        assertThat(warnings).containsExactly(new XmlWarning("ESPELHO_DIFERENTE_DO_FORNECEDOR", 1, 1));
    }

    @Test
    void aRuleChangedAfterTheRectificationWarnsTheNoteOnlyOnce() {
        ProductRules rules = ProductRules.of(List.of(rule("KIT-01", "1556", AT.plusDays(30))));
        XmlNote stale = note("r", AT, item("KIT-01", "6102", "2102"));
        assertThat(XmlPreviewBuilder.warnings(List.of(stale), rules)).containsExactly(new XmlWarning("RETIFICACAO_ANTERIOR_A_REGRA", 1, 0));
        ProductRules old = ProductRules.of(List.of(rule("KIT-01", "1556", AT.minusDays(1))));
        assertThat(XmlPreviewBuilder.warnings(List.of(stale), old)).isEmpty();
    }

    @Test
    void aNoteNotRectifiedWithARuleThatWouldChangeItsCfopWarns() {
        ProductRules rules = ProductRules.of(List.of(rule("KIT-01", "1556", AT)));
        XmlNote withRule = note(null, null, item("KIT-01", "6102", "6102"));
        XmlNote equalRule = note(null, null, item("KIT-01", "6556", "6556"));
        assertThat(XmlPreviewBuilder.warnings(List.of(withRule), rules)).containsExactly(new XmlWarning("NAO_RETIFICADA_COM_REGRA", 1, 0));
        assertThat(XmlPreviewBuilder.warnings(List.of(equalRule), rules)).isEmpty();
    }

    @Test
    void theReasonsComeInTheOrderOfTheSpec() {
        var lines = XmlPreviewBuilder.excludedOf(List.of(ExclusionReason.RETIFICADA_INCONSISTENTE, ExclusionReason.XML_ILEGIVEL,
                ExclusionReason.CFOP_RETIFICADO_INVALIDO, ExclusionReason.DIVERGENTE, ExclusionReason.CFOP_RETIFICADO_SAIDA,
                ExclusionReason.CANCELADA, ExclusionReason.DIVERGENTE));
        assertThat(lines).extracting("reason").containsExactly("CANCELADA", "DIVERGENTE", "CFOP_RETIFICADO_SAIDA",
                "CFOP_RETIFICADO_INVALIDO", "XML_ILEGIVEL", "RETIFICADA_INCONSISTENTE");
        assertThat(lines.get(1).notes()).isEqualTo(2);
    }

    @Test
    void theSummaryGroupsByCfopsAndCountsNotesAndItems() {
        XmlNote first = note("r", AT, item("A", "6124", "2124"));
        XmlNote second = note("r", AT, item("B", "6124", "2124"), new ItemRow(UUID.randomUUID(), 2, "C", "Item", "6124", BigDecimal.TEN, "2124"));
        var summary = XmlPreviewBuilder.summary(List.of(first, second));
        assertThat(summary).hasSize(1);
        assertThat(summary.get(0).notes()).isEqualTo(2);
        assertThat(summary.get(0).items()).isEqualTo(3);
        assertThat(summary.get(0).sameAsSupplier()).isTrue();
    }
}
