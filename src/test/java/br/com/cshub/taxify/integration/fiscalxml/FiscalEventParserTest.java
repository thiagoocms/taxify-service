package br.com.cshub.taxify.integration.fiscalxml;

import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentEvent;
import br.com.cshub.taxify.support.CteXmls;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

public class FiscalEventParserTest {

    static final String KEY = "35241112345678000199550010000012341000012345";

    /** A procEventoNFe as SEFAZ/SIEG return it - shared with other tests. */
    public static String procEvento(String tpEvento, String detail, String cStat) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <procEventoNFe xmlns="http://www.portalfiscal.inf.br/nfe" versao="1.00">
                  <evento versao="1.00">
                    <infEvento Id="ID%s%s01">
                      <cOrgao>35</cOrgao><tpAmb>1</tpAmb><CNPJ>12345678000199</CNPJ>
                      <chNFe>%s</chNFe>
                      <dhEvento>2026-11-20T10:15:30-03:00</dhEvento>
                      <tpEvento>%s</tpEvento><nSeqEvento>1</nSeqEvento><verEvento>1.00</verEvento>
                      <detEvento versao="1.00">%s</detEvento>
                    </infEvento>
                  </evento>
                  <retEvento versao="1.00">
                    <infEvento><cStat>%s</cStat><nProt>135260000123456</nProt></infEvento>
                  </retEvento>
                </procEventoNFe>
                """.formatted(tpEvento, KEY, KEY, tpEvento, detail, cStat);
    }

    private final FiscalEventParser parser = new FiscalEventParser();

    @Test
    void readsARegisteredCancellation() {
        String xml = procEvento("110111", "<descEvento>Cancelamento</descEvento><nProt>1</nProt><xJust>Erro no valor</xJust>", "135");

        FiscalEventData event = parser.parse(xml.getBytes(StandardCharsets.UTF_8)).orElseThrow();

        assertThat(event.accessKey()).isEqualTo(KEY);
        assertThat(event.type()).isEqualTo("110111");
        assertThat(event.description()).isEqualTo("Cancelamento");
        assertThat(event.text()).isEqualTo("Erro no valor");
        assertThat(event.eventAt()).isEqualTo(LocalDateTime.of(2026, 11, 20, 10, 15, 30));
        assertThat(event.protocol()).isEqualTo("135260000123456");
        assertThat(event.isCancellation()).isTrue();
    }

    @Test
    void correctionLetterKeepsItsTextAndIsNotACancellation() {
        String xml = procEvento("110110", "<descEvento>Carta de Correcao</descEvento><xCorrecao>CFOP correto 5102</xCorrecao>", "135");

        FiscalEventData event = parser.parse(xml.getBytes(StandardCharsets.UTF_8)).orElseThrow();

        assertThat(event.text()).isEqualTo("CFOP correto 5102");
        assertThat(event.isCancellation()).isFalse();
    }

    @Test
    void rejectedCancellationChangesNothing() {
        String xml = procEvento("110111", "<descEvento>Cancelamento</descEvento>", "573");

        FiscalEventData event = parser.parse(xml.getBytes(StandardCharsets.UTF_8)).orElseThrow();

        assertThat(event.registered()).isFalse();
        assertThat(event.isCancellation()).isFalse();
    }

    @Test
    void aNoteIsNotAnEvent() {
        String nfe = "<nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\"><NFe><infNFe Id=\"NFe" + KEY + "\"/></NFe></nfeProc>";

        assertThat(parser.parse(nfe.getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(parser.parse("not xml".getBytes(StandardCharsets.UTF_8))).isEmpty();
    }

    @Test
    void readsARegisteredCteCancellationOfTheCte400Layout() {
        // procEventoCTe = eventoCTe + retEventoCTe (TProcEvento, pacote de liberacao CT-e 4.00)
        String key = NsuXmls.key(NsuXmls.OUTSIDER, "2611", "57", 1);
        byte[] xml = CteXmls.cancellation(key, NsuXmls.OUTSIDER,
                "2026-11-20T10:15:30-03:00");

        FiscalEventData event = parser.parse(xml).orElseThrow();

        assertThat(event.accessKey()).isEqualTo(key);
        assertThat(event.type()).isEqualTo("110111");
        assertThat(event.protocol()).isEqualTo("126000000000002");
        assertThat(event.isCancellation()).isTrue();
    }

    // ------------------------------------------------------------------ events of the national NFS-e

    @Test
    void readsARegisteredCancellationOfTheNationalNfse() {
        String key = NsuXmls.nfseKey(NsuXmls.E1, 101);

        FiscalEventData event = parser.parse(NsuXmls.nfseEvent("101101", key, NsuXmls.E1, "2026-11-20T10:15:30-03:00")).orElseThrow();

        assertThat(event.accessKey()).isEqualTo(key);
        assertThat(event.type()).isEqualTo("101101");
        assertThat(event.description()).isEqualTo("Cancelamento de NFS-e");
        assertThat(event.sequence()).isEqualTo(1);
        assertThat(event.eventAt()).isEqualTo(LocalDateTime.of(2026, 11, 20, 10, 15, 30));
        assertThat(event.text()).isEqualTo("Cancelamento ficticio de teste");
        assertThat(event.protocol()).isNull();
        assertThat(event.registered()).isTrue();
        // the cancelling set of the national NFS-e is the one of FiscalDocumentEvent (101101, 105102), as the ADN
        assertThat(FiscalDocumentEvent.CANCELLATION_TYPES).contains(event.type());
    }

    @Test
    void readsTheCancellationBySubstitutionWithTheKeyOfTheReplacedNote() {
        String key = NsuXmls.nfseKey(NsuXmls.E1, 101);

        FiscalEventData event = parser.parse(NsuXmls.nfseEvent("105102", key, NsuXmls.E1, "2026-11-20T10:15:30-03:00")).orElseThrow();

        assertThat(event.accessKey()).isEqualTo(key); // chNFSe, never chSubstituta
        assertThat(event.type()).isEqualTo("105102");
        assertThat(event.registered()).isTrue();
    }

    @Test
    void anotherNationalEventIsReadWithItsOwnTypeAndTheTypeFallsBackToTheRequestId() {
        String key = NsuXmls.nfseKey(NsuXmls.E1, 101);
        assertThat(parser.parse(NsuXmls.nfseEvent("203202", key, NsuXmls.E2, "2026-11-20T10:15:30-03:00")).orElseThrow().type())
                .isEqualTo("203202");

        String withoutGroup = new String(NsuXmls.nfseEvent("101101", key, NsuXmls.E1, "2026-11-20T10:15:30-03:00"), StandardCharsets.UTF_8)
                .replaceAll("<e101101>.*</e101101>", "");
        assertThat(parser.parse(withoutGroup.getBytes(StandardCharsets.UTF_8)).orElseThrow().type()).isEqualTo("101101");
    }

    @Test
    void aNationalEventWithoutTheKeyAndTheNoteItselfAreNotEvents() {
        String key = NsuXmls.nfseKey(NsuXmls.E1, 101);
        String withoutKey = new String(NsuXmls.nfseEvent("101101", key, NsuXmls.E1, "2026-11-20T10:15:30-03:00"), StandardCharsets.UTF_8)
                .replace("<chNFSe>" + key + "</chNFSe>", "");

        assertThat(parser.parse(withoutKey.getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(parser.parse(NsuXmls.nfse(NsuXmls.E1, NsuXmls.E2, "2026-11-10T10:00:00-03:00", 101))).isEmpty();
    }
}
