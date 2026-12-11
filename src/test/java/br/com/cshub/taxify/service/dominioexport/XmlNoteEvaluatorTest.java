package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.enumerated.ReviewStatus;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.Version;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.XmlNote;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** XES-RN-02, 04 to 08 and the warning of P-XES-02 (CT-XES-01 to 08, 15). */
class XmlNoteEvaluatorTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 3, 10, 0);

    private static NoteRow note(String rectifiedPath, FiscalDocumentStatus status, CompanyDocumentRole role, ReviewStatus review) {
        return new NoteRow(UUID.randomUUID(), "9101", "1", AT, "K", status, role, review, "11444777000161", "xml/o.xml", null,
                BigDecimal.TEN, "2", rectifiedPath, rectifiedPath == null ? null : AT, "Fornecedor Exemplo");
    }

    private static NoteRow note(String rectifiedPath) {
        return note(rectifiedPath, FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.PENDING);
    }

    private static ItemRow item(int number, String supplier, String effective) {
        return new ItemRow(UUID.randomUUID(), number, "KIT-" + number, "Item", supplier, BigDecimal.TEN, effective);
    }

    @Test
    void aNoteWithoutRectifiedFileGoesOriginalEvenWhenTheCfopsDiffer() {
        XmlNote note = XmlNoteEvaluator.evaluate(note(null), List.of(item(1, "6124", "2124")), false);
        assertThat(note.exportable()).isTrue();
        assertThat(note.version()).isEqualTo(Version.ORIGINAL);
        assertThat(note.mirrorItems()).isEmpty();
    }

    @Test
    void aRectifiedNoteWithTheSameCfopsIsRectifiedWithoutMirror() {
        XmlNote note = XmlNoteEvaluator.evaluate(note("xml/r.xml"), List.of(item(1, "2102", "2102")), false);
        assertThat(note.version()).isEqualTo(Version.RETIFICADA);
        assertThat(note.mirrorItems()).isEmpty();
    }

    @Test
    void rectifiedItemsGetTheMirrorAndTheOthersStay() {
        XmlNote note = XmlNoteEvaluator.evaluate(note("xml/r.xml"),
                List.of(item(1, "6124", "2124"), item(2, "6102", "2556"), item(3, "6102", "6102")), false);
        assertThat(note.version()).isEqualTo(Version.RETIFICADA_COM_ESPELHO);
        assertThat(note.mirrorItems()).hasSize(2);
        assertThat(note.mirrorItems().get(0).result().mirror()).isEqualTo("6124");
        assertThat(note.mirrorItems().get(0).sameAsSupplier()).isTrue();
        assertThat(note.mirrorItems().get(0).operationChanged()).isFalse();
        assertThat(note.mirrorItems().get(1).result().mirror()).isEqualTo("6556");
        assertThat(note.mirrorItems().get(1).sameAsSupplier()).isFalse();
        assertThat(note.mirrorItems().get(1).operationChanged()).isTrue();
    }

    @Test
    void anExitCfopLeavesTheWholeNoteOutAndAnInvalidOneToo() {
        assertThat(XmlNoteEvaluator.evaluate(note("xml/r.xml"), List.of(item(1, "5405", "6405")), false).reason())
                .isEqualTo(ExclusionReason.CFOP_RETIFICADO_SAIDA);
        XmlNote mixed = XmlNoteEvaluator.evaluate(note("xml/r.xml"), List.of(item(1, "6124", "2124"), item(2, "6102", "212")), false);
        assertThat(mixed.reason()).isEqualTo(ExclusionReason.CFOP_RETIFICADO_INVALIDO);
        assertThat(mixed.exportable()).isFalse();
    }

    @Test
    void canceledOwnIssueAndDivergentComeBeforeTheCfopReasons() {
        List<ItemRow> items = List.of(item(1, "5405", "6405"));
        assertThat(XmlNoteEvaluator.evaluate(note("r", FiscalDocumentStatus.CANCELED, CompanyDocumentRole.RECIPIENT, ReviewStatus.PENDING), items, false).reason())
                .isEqualTo(ExclusionReason.CANCELADA);
        assertThat(XmlNoteEvaluator.evaluate(note("r", FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.ISSUER, ReviewStatus.PENDING), items, false).reason())
                .isEqualTo(ExclusionReason.EMISSAO_PROPRIA);
        assertThat(XmlNoteEvaluator.evaluate(note("r", FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.DIVERGENT), items, false).reason())
                .isEqualTo(ExclusionReason.DIVERGENTE);
        assertThat(XmlNoteEvaluator.evaluate(note("r", FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.DIVERGENT), List.of(item(1, "6124", "2124")), true).exportable())
                .isTrue();
        assertThat(XmlNoteEvaluator.evaluate(note(null), List.of(), false).reason()).isEqualTo(ExclusionReason.RESUMO_SEM_XML_COMPLETO);
    }
}
