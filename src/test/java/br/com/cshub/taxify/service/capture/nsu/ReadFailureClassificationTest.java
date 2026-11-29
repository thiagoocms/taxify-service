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

    private void assertUnparsedNfse(String xml, String root, String namespace) {
        ReadFailure failure = failureOf(bytes(xml));
        assertThat(failure.reason()).isEqualTo(ReadFailureReason.NFSE_UNPARSED);
        assertThat(failure.rootElement()).isEqualTo(root);
        assertThat(failure.rootNamespace()).isEqualTo(namespace);
    }

    @Test
    void anUnreadMunicipalNfseKeepsTheLocalRootAndTheNamespaceOfItsLayout() {
        // synthetic, no data of a note: only the shape that makes the reader recognize and then not understand it
        assertUnparsedNfse("<ns2:CompNfse xmlns:ns2=\"http://www.abrasf.org.br/nfse.xsd\"><ns2:Nfse><ns2:InfNfse/></ns2:Nfse></ns2:CompNfse>",
                "CompNfse", "http://www.abrasf.org.br/nfse.xsd");
        assertUnparsedNfse("<ConsultarNfseResposta xmlns=\"http://www.ginfes.com.br/servico_consultar_nfse_resposta_v03.xsd\">"
                        + "<ListaNfse><CompNfse><Nfse><InfNfse/></Nfse></CompNfse></ListaNfse></ConsultarNfseResposta>",
                "ConsultarNfseResposta", "http://www.ginfes.com.br/servico_consultar_nfse_resposta_v03.xsd");
        assertUnparsedNfse("<e:CompNfse xmlns:e=\"http://www.betha.com.br/e-nota-contribuinte-ws\"><e:Nfse><e:InfNfse/></e:Nfse></e:CompNfse>",
                "CompNfse", "http://www.betha.com.br/e-nota-contribuinte-ws");
        assertUnparsedNfse("<tc:CompNfse xmlns:tc=\"http://www.issnetonline.com.br/webserviceabrasf/vsd/tipos_complexos.xsd\">"
                        + "<tc:Nfse><tc:InfNfse/></tc:Nfse></tc:CompNfse>",
                "CompNfse", "http://www.issnetonline.com.br/webserviceabrasf/vsd/tipos_complexos.xsd");
        assertUnparsedNfse("<NFSe xmlns=\"http://www.sped.fazenda.gov.br/nfse\"><infNFSe/></NFSe>", "NFSe",
                "http://www.sped.fazenda.gov.br/nfse");
    }

    @Test
    void theRootIsKeptWithABomADeclarationAndAnOverlongNamespaceIsCut() {
        String body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><ns2:CompNfse xmlns:ns2=\"http://www.abrasf.org.br/nfse.xsd\"><ns2:InfNfse/></ns2:CompNfse>";
        byte[] withBom = ("﻿" + body).getBytes(StandardCharsets.UTF_8);
        assertThat(failureOf(withBom).rootElement()).isEqualTo("CompNfse");
        String longUri = "http://prefeitura.exemplo.test/" + "x".repeat(200);
        ReadFailure cut = failureOf(bytes("<CompNfse xmlns=\"" + longUri + "\"><InfNfse/></CompNfse>"));
        assertThat(cut.rootNamespace()).hasSize(ReadFailure.NAMESPACE_MAX).isEqualTo(longUri.substring(0, ReadFailure.NAMESPACE_MAX));
        // an unknown type that is well formed keeps the root with prefix and without it
        ReadFailure unknown = failureOf(bytes("<p:retorno_lote xmlns:p=\"http://layout.exemplo.test/v1\"><p:x/></p:retorno_lote>"));
        assertThat(unknown.reason()).isEqualTo(ReadFailureReason.UNKNOWN_ROOT);
        assertThat(unknown.rootElement()).isEqualTo("retorno_lote");
        assertThat(unknown.rootNamespace()).isEqualTo("http://layout.exemplo.test/v1");
    }

    @Test
    void aNamespaceIsKeptOnlyAsAPlainSchemaAddress() {
        for (String kept : new String[]{"http://www.abrasf.org.br/nfse.xsd", "http://www.sped.fazenda.gov.br/nfse",
                "http://www.ginfes.com.br/servico_consultar_nfse_resposta_v03.xsd", "http://www.betha.com.br/e-nota-contribuinte-ws",
                "http://www.issnetonline.com.br/webserviceabrasf/vsd/tipos_complexos.xsd", "http://www.portalfiscal.inf.br/nfe"}) {
            assertThat(ReadFailure.sanitizeNamespace(kept)).isEqualTo(kept);
        }
        for (String dropped : new String[]{"http://prefeitura.exemplo.test/nfse/12345678000195",
                "http://exemplo.test/" + "1".repeat(44), "http://exemplo.test/a@exemplo.test", "mailto:a@exemplo.test",
                "http://exemplo.test/nfse.xsd?id=1", "http://exemplo.test/x#frag", "http://user:senha@exemplo.test/x",
                "http://exemplo.test:8080/x", "http://exemplo.test/a/b/c/d/e", "urn:exemplo:layout"}) {
            assertThat(ReadFailure.sanitizeNamespace(dropped)).as(dropped).isNull();
        }
        FiscalXmlEnvelope envelope = reader.read(bytes("<CompNfse xmlns=\"http://p.exemplo.test/12345678000195\"><InfNfse/></CompNfse>"));
        assertThat(envelope.rootNamespace()).isNull();
        assertThat(envelope.rootElement()).isEqualTo("CompNfse");
    }

    @Test
    void anNfseThatIsNotWellFormedHasNoRootNorNamespace() {
        ReadFailure failure = failureOf(bytes("<CompNfse xmlns=\"http://www.abrasf.org.br/nfse.xsd\"><InfNfse>"));
        assertThat(failure.reason()).isEqualTo(ReadFailureReason.NFSE_UNPARSED);
        assertThat(failure.rootElement()).isNull();
        assertThat(failure.rootNamespace()).isNull();
    }

    @Test
    void aRootThatIsNotAPlainSchemaNameIsDroppedAndNothingElseIsKept() {
        // CT-N2-25: a name longer than 40 chars, or starting with a digit or holding other symbols, is dropped
        ReadFailure failure = failureOf(bytes("<" + "b".repeat(50) + "><x/></" + "b".repeat(50) + ">"));
        assertThat(failure.reason()).isEqualTo(ReadFailureReason.UNKNOWN_ROOT);
        assertThat(failure.rootElement()).isNull();
        assertThat(ReadFailure.sanitizeRoot("a:b")).isNull();
        assertThat(ReadFailure.sanitizeRoot("a-b_c.d")).isEqualTo("a-b_c.d");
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
