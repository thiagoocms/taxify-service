package br.com.cshub.taxify.service;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** NP-RN-13: the file name carries the note number (letters and digits) or the id - never a CNPJ or a key. */
class NfsePdfServiceTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void theNameIsTheNumberWithoutSeparatorsOrTheIdWhenThereIsNone() {
        assertThat(NfsePdfService.fileName("4567", null, ID)).isEqualTo("nfse-4567.pdf");
        assertThat(NfsePdfService.fileName("2026/45-A", null, ID)).isEqualTo("nfse-202645A.pdf");
        assertThat(NfsePdfService.fileName(null, "88", ID)).isEqualTo("nfse-88.pdf");
        assertThat(NfsePdfService.fileName(" ", "../..", ID)).isEqualTo("nfse-" + ID + ".pdf");
        assertThat(NfsePdfService.fileName("\"; x=1", null, ID)).isEqualTo("nfse-x1.pdf");
    }
}
