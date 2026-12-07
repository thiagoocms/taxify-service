package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Warning;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.enumerated.ReviewStatus;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedItem;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedNote;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The warnings of the preview: a split note (DOM-RN-12) and a split note whose items do not add up to the vNF. Fictitious data. */
class PreviewBuilderWarningsTest {

    private static EvaluatedNote note(String total, List<String> itemValues, String... cfops) {
        NoteRow row = new NoteRow(UUID.randomUUID(), "9001", "1", LocalDateTime.of(2026, 11, 20, 10, 0), "k",
                FiscalDocumentStatus.AUTHORIZED, CompanyDocumentRole.RECIPIENT, ReviewStatus.PENDING, "11444777000161", "xml/a.xml",
                null, total == null ? null : new BigDecimal(total), "2");
        List<EvaluatedItem> items = new java.util.ArrayList<>();
        for (int index = 0; index < itemValues.size(); index++) {
            items.add(new EvaluatedItem(new ItemRow(row.id(), index + 1, "P" + index, "desc", "6124",
                    itemValues.get(index) == null ? null : new BigDecimal(itemValues.get(index))), null));
        }
        return new EvaluatedNote(row, null, items, new TreeSet<>(List.of(cfops)));
    }

    @Test
    void aSplitNoteWhoseItemsAddUpToTheTotalOnlyWarnsAboutTheSplit() {
        List<Warning> warnings = PreviewBuilder.warnings(List.of(note("100.00", List.of("60.00", "40.00"), "1556", "2124")));

        assertThat(warnings).containsExactly(new Warning("NOTA_DIVIDIDA_EM_CFOPS", 1));
    }

    @Test
    void aSplitNoteWhoseItemsDoNotAddUpToTheTotalAlsoWarnsAboutTheSum() {
        List<Warning> warnings = PreviewBuilder.warnings(List.of(
                note("110.00", List.of("60.00", "40.00"), "1556", "2124"),
                note("100.00", List.of("60.00", "40.00"), "1556", "2124"),
                note("999.00", List.of("999.00"), "1556")));

        assertThat(warnings).containsExactly(new Warning("NOTA_DIVIDIDA_EM_CFOPS", 2), new Warning("SOMA_DIFERENTE_VNF", 1));
    }

    @Test
    void noSplitNoteNoWarning() {
        assertThat(PreviewBuilder.warnings(List.of(note("100.00", List.of("90.00"), "1556")))).isEmpty();
    }
}
