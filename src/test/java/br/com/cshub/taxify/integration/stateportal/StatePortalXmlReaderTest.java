package br.com.cshub.taxify.integration.stateportal;

import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** PES-RN-08: the classification of each entry of the e-Fisco package (fictitious XMLs). */
class StatePortalXmlReaderTest {

    @Test
    void anAuthorizedNoteGivesKeyModelIssuerDirectionAndTheRecifeDay() {
        // 02:30 UTC of 11/11 is 23:30 of 10/11 in Recife
        byte[] xml = NsuXmls.nfe("65", NsuXmls.E1, null, "2026-11-11T02:30:00+00:00", 7, "5102", "10.00");

        StatePortalXmlReader.Entry entry = StatePortalXmlReader.read("chave.xml", xml);

        assertThat(entry.kind()).isEqualTo(StatePortalXmlReader.Kind.NOTE);
        assertThat(entry.accessKey()).isEqualTo(NsuXmls.key(NsuXmls.E1, "2611", "65", 7));
        assertThat(entry.model()).isEqualTo("65");
        assertThat(entry.issuerCnpj()).isEqualTo(NsuXmls.E1);
        assertThat(entry.outbound()).isTrue();
        assertThat(entry.issueDate()).isEqualTo(LocalDate.of(2026, 11, 10));
    }

    @Test
    void ctePassageAndUnreadableFilesAreClassifiedWithoutParsingTheIgnoredOnes() {
        byte[] garbage = "nao e xml".getBytes(StandardCharsets.UTF_8);

        assertThat(StatePortalXmlReader.read("123_cteAtz.xml", garbage).kind())
                .isEqualTo(StatePortalXmlReader.Kind.IGNORED_CTE_AUTHORIZED);
        assertThat(StatePortalXmlReader.read("123_RegPassag.xml", garbage).kind())
                .isEqualTo(StatePortalXmlReader.Kind.IGNORED_PASSAGE_RECORD);
        assertThat(StatePortalXmlReader.read("123.xml", garbage).kind()).isEqualTo(StatePortalXmlReader.Kind.PARSE_ERROR);
        assertThat(StatePortalXmlReader.read("cfe.xml", NsuXmls.cfe()).kind()).isEqualTo(StatePortalXmlReader.Kind.UNSUPPORTED);
    }

    @Test
    void aCancellationIsAnEventWithTheKeyOfTheNote() {
        String key = NsuXmls.key(NsuXmls.E1, "2611", "55", 9);

        StatePortalXmlReader.Entry entry = StatePortalXmlReader.read("ev.xml",
                NsuXmls.cancellation(key, NsuXmls.E1, "2026-11-12T10:00:00-03:00"));

        assertThat(entry.kind()).isEqualTo(StatePortalXmlReader.Kind.EVENT);
        assertThat(entry.accessKey()).isEqualTo(key);
    }

    @Test
    void anExternalEntityIsNeverResolved() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><nfeProc>&e;</nfeProc>";

        assertThat(StatePortalXmlReader.read("x.xml", xxe.getBytes(StandardCharsets.UTF_8)).kind())
                .isIn(StatePortalXmlReader.Kind.PARSE_ERROR, StatePortalXmlReader.Kind.UNSUPPORTED);
    }
}
