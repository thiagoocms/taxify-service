package br.com.cshub.taxify.domain.capture.cte;

import br.com.cshub.taxify.domain.capture.cte.CteDistClassifier.Decision;
import br.com.cshub.taxify.enumerated.FiscalXmlKind;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelope;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelopeReader;
import br.com.cshub.taxify.support.CteXmls;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** CTD-RN-10 (CT-09, CA-CTD-08): the documents of the distribution classified by their content. Fictitious data. */
class CteDistClassifierTest {

    private static final String E1 = NsuXmls.E1;
    private static final String CARRIER = NsuXmls.OUTSIDER;
    private static final String OTHER = NsuXmls.OTHER;
    private static final String DH = "2026-11-20T10:00:00-03:00";
    private final FiscalXmlEnvelopeReader reader = new FiscalXmlEnvelopeReader();

    private Decision classify(byte[] xml) {
        FiscalXmlEnvelope envelope = reader.read(xml);
        return CteDistClassifier.classify(envelope.kind(), envelope.failure(), envelope.rootElement(), envelope.accessKey(),
                envelope.participants(), E1);
    }

    static byte[] wrapped(String root, String inner, String model) {
        String key = NsuXmls.key(CARRIER, "2611", model, 9);
        return ("<" + root + " xmlns=\"http://www.portalfiscal.inf.br/cte\" versao=\"4.00\"><" + inner + "><infCte Id=\"CTe" + key
                + "\" versao=\"4.00\"><ide><mod>" + model + "</mod><tpCTe>5</tpCTe><dhEmi>" + DH + "</dhEmi></ide>"
                + "<emit><CNPJ>" + CARRIER + "</CNPJ></emit><rem><CNPJ>" + E1 + "</CNPJ></rem></infCte></" + inner + "></" + root + ">")
                .getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void aCteOfModel57WithTheCompanyInAGroupIsStored() {
        // toma4 with E1; and E1 sender with toma3 = 0 (remetente)
        assertThat(classify(NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 1, List.of()))).isEqualTo(Decision.STORE_CTE);
        assertThat(classify(NsuXmls.cte("57", CARRIER, E1, OTHER, "0", null, DH, 2, List.of()))).isEqualTo(Decision.STORE_CTE);
    }

    @Test
    void aCteWithTheCompanyOnlyInAutXmlIsNotParticipant() {
        byte[] onlyAutXml = CteXmls.withAutXml(NsuXmls.cte("57", CARRIER, OTHER, OTHER, "0", null, DH, 3, List.of()), E1);
        assertThat(classify(onlyAutXml)).isEqualTo(Decision.NOT_PARTICIPANT);
    }

    @Test
    void cteOsGtveSimplifiedAndUnknownRootsAreUnsupported() {
        assertThat(classify(NsuXmls.cte("67", CARRIER, E1, OTHER, "0", null, DH, 4, List.of()))).isEqualTo(Decision.UNSUPPORTED);
        assertThat(classify(wrapped("GTVeProc", "GTVe", "64"))).isEqualTo(Decision.UNSUPPORTED);
        assertThat(classify(wrapped("cteSimpProc", "CTeSimp", "57"))).isEqualTo(Decision.UNSUPPORTED);
        assertThat(classify("<mdfeProc xmlns=\"http://www.portalfiscal.inf.br/mdfe\"><MDFe/></mdfeProc>"
                .getBytes(StandardCharsets.UTF_8))).isEqualTo(Decision.UNSUPPORTED);
    }

    @Test
    void anEventIsStoredOnlyWhenItsKeyIsOfModel57() {
        assertThat(classify(CteXmls.cancellation(NsuXmls.key(CARRIER, "2611", "57", 5), CARRIER, DH))).isEqualTo(Decision.STORE_EVENT);
        assertThat(classify(CteXmls.cancellation(NsuXmls.key(CARRIER, "2611", "67", 6), CARRIER, DH))).isEqualTo(Decision.UNSUPPORTED);
    }

    @Test
    void whatDoesNotOpenIsAReadFailure() {
        assertThat(classify("nao e xml".getBytes(StandardCharsets.UTF_8))).isEqualTo(Decision.PARSE_ERROR);
        assertThat(CteDistClassifier.classify(FiscalXmlKind.EVENT, null, "procEventoCTe", "123", Set.of(), E1))
                .isEqualTo(Decision.PARSE_ERROR);
        assertThat(CteDistClassifier.classify(FiscalXmlKind.UNREADABLE, ReadFailureReason.EMPTY_FILE, null, null, Set.of(), E1))
                .isEqualTo(Decision.PARSE_ERROR);
        assertThat(CteDistClassifier.classify(null, null, null, null, Set.of(), E1)).isEqualTo(Decision.PARSE_ERROR);
    }

    @Test
    void anNfeIsNoCteOfThisChannel() {
        assertThat(classify(NsuXmls.nfe(CARRIER, E1, DH, 7))).isEqualTo(Decision.UNSUPPORTED);
    }
}
