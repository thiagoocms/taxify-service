package br.com.cshub.taxify.mapper.fiscaldocument;

import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.support.TestNotes;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** The XML tab of the detail needs to know whether a rectified version exists ({@code retificada}). */
class FiscalXmlApiMapperRectifiedTest {

    @Test
    void theDetailSaysTheNoteHasARectifiedXml() {
        GoodsInvoice note = TestNotes.note(TestNotes.company(TestNotes.COMPANY_CNPJ))
                .rectified("rectified/note.xml", LocalDateTime.of(2026, 12, 7, 10, 35)).build();

        assertThat(FiscalXmlApiMapper.detailFromColumns(note, 0).retificada()).isTrue();
        assertThat(FiscalXmlApiMapper.toSummary(note, 0, java.util.List.of(), null).retificada()).isTrue();
    }

    @Test
    void theDetailSaysTheNoteHasNoRectifiedXmlWhenThereIsNone() {
        GoodsInvoice note = TestNotes.note(TestNotes.company(TestNotes.COMPANY_CNPJ)).build();

        assertThat(FiscalXmlApiMapper.detailFromColumns(note, 0).retificada()).isFalse();
    }
}
