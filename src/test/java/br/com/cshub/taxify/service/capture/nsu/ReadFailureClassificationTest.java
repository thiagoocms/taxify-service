package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.NsuReach;
import br.com.cshub.taxify.domain.capture.nsu.ReadFailure;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelope;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelopeReader;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static org.assertj.core.api.Assertions.assertThat;

/** N2-RN-29 and 30: why a file was not read, and only the reason and the root element are kept (CA-N2-21, CT-N2-24, 25). */
class ReadFailureClassificationTest {

    private static final NsuReach REACH = NsuReach.of(LocalDate.of(2026, 11, 27), 1, ZoneId.of("America/Recife"));
    private final FiscalXmlEnvelopeReader reader = new FiscalXmlEnvelopeReader();
    private final NsuRouting.FirmCompanies firm = new NsuRouting.FirmCompanies().add(E1, UUID.randomUUID());

    private ReadFailure failureOf(byte[] xml) {
        NsuRouting.Decision decision = NsuRouting.route(reader.read(xml), REACH, firm, Set.of());
        assertThat(decision.outcome()).isEqualTo(NsuRouting.Outcome.UNREADABLE);
        return decision.failure();
    }

    private static byte[] bytes(String xml) {
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void anEmptyFileAndAFileThatIsNotXmlHaveTheirOwnReasonAndNoRoot() {
        assertThat(failureOf(new byte[0])).isEqualTo(ReadFailure.of(ReadFailureReason.EMPTY_FILE, null));
        assertThat(failureOf(bytes("not xml"))).isEqualTo(ReadFailure.of(ReadFailureReason.NOT_XML, null));
    }

    @Test
    void aValidXmlOfAnUnknownTypeKeepsOnlyTheNameOfItsRoot() {
        ReadFailure failure = failureOf(bytes("<?xml version=\"1.0\"?><mdfeProc xmlns=\"http://www.portalfiscal.inf.br/mdfe\">"
                + "<MDFe><infMDFe Id=\"MDFe1\"/></MDFe></mdfeProc>"));
        assertThat(failure.reason()).isEqualTo(ReadFailureReason.UNKNOWN_ROOT);
        assertThat(failure.rootElement()).isEqualTo("mdfeProc");
    }

    @Test
    void anEventWithoutAKeyIsTheReasonOfCT_N2_24() {
        String event = "<procEventoNFSe xmlns=\"http://www.portalfiscal.inf.br/nfe\"><evento><infEvento Id=\"ID1\">"
                + "<dhEvento>2026-11-20T10:00:00-03:00</dhEvento></infEvento></evento></procEventoNFSe>";
        ReadFailure failure = failureOf(bytes(event));
        assertThat(failure.reason()).isEqualTo(ReadFailureReason.EVENT_WITHOUT_KEY);
        assertThat(failure.rootElement()).isEqualTo("procEventoNFSe");
        assertThat(failure.nsu()).isNull();
    }

    @Test
    void anEventWithoutADateAndANoteWithoutADateAreTold() {
        String key = NsuXmls.key(E1, "2611", "55", 1);
        String event = "<procEventoNFe><evento><infEvento Id=\"ID1\"><chNFe>" + key + "</chNFe></infEvento></evento></procEventoNFe>";
        assertThat(failureOf(bytes(event)).reason()).isEqualTo(ReadFailureReason.EVENT_WITHOUT_DATE);
        ReadFailure note = failureOf(NsuXmls.nfe(E1, null, "sem-data", 1));
        assertThat(note.reason()).isEqualTo(ReadFailureReason.DOCUMENT_WITHOUT_DATE);
        assertThat(note.rootElement()).isEqualTo("nfeProc");
    }

    @Test
    void aRootThatIsNotAPlainSchemaNameIsDroppedAndNothingElseIsKept() {
        // CT-N2-25: "a-b" does not fit ^[A-Za-z][A-Za-z0-9]{0,39}$
        ReadFailure failure = failureOf(bytes("<a-b><x/></a-b>"));
        assertThat(failure.reason()).isEqualTo(ReadFailureReason.UNKNOWN_ROOT);
        assertThat(failure.rootElement()).isNull();
        FiscalXmlEnvelope envelope = reader.read(bytes("<" + "a".repeat(41) + "/>"));
        assertThat(envelope.rootElement()).isNull();
        assertThat(ReadFailure.sanitizeRoot("procEventoNFSe")).isEqualTo("procEventoNFSe");
        assertThat(ReadFailure.sanitizeRoot("1abc")).isNull();
        assertThat(ReadFailure.sanitizeRoot("a b")).isNull();
        // the ingestion's reason is also a closed-list code, never free text
        assertThat(new ReadFailure(ReadFailureReason.INGESTION_REJECTED, null, null, "nota 123 do cliente").ingestionReason()).isNull();
        assertThat(new ReadFailure(ReadFailureReason.INGESTION_REJECTED, null, null, "OTHER").ingestionReason()).isEqualTo("OTHER");
    }
}
