package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.NsuReach;
import br.com.cshub.taxify.enumerated.FiscalXmlKind;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelope;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelopeReader;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.E2;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The events of the national NFS-e ({@code evento} in http://www.sped.fazenda.gov.br/nfse) in the NSU: read as events
 * (they were {@code NFSE_UNPARSED}) and distributed like the NF-e/CT-e ones (NSU-RN-03, 23, 36). Fictitious XMLs.
 */
class NsuNfseEventRoutingTest {

    private static final NsuReach REACH = NsuReach.of(LocalDate.of(2026, 11, 27), 1, ZoneId.of("America/Recife"));
    private static final UUID COMPANY_1 = UUID.randomUUID();
    private static final UUID COMPANY_2 = UUID.randomUUID();
    private static final String KEY_OF_E1 = NsuXmls.nfseKey(E1, 101);
    private static final String KEY_OF_OUTSIDER = NsuXmls.nfseKey(OUTSIDER, 102);

    private final FiscalXmlEnvelopeReader reader = new FiscalXmlEnvelopeReader();
    private final NsuRouting.FirmCompanies firm = new NsuRouting.FirmCompanies().add(E1, COMPANY_1).add(E2, COMPANY_2);

    private NsuRouting.Decision route(byte[] xml, Set<UUID> holders) {
        return NsuRouting.route(reader.read(xml), REACH, firm, holders);
    }

    @Test
    void aCancellationIsAnEventWithTheKeyTheAuthorAndTheEventTime() {
        FiscalXmlEnvelope envelope = reader.read(NsuXmls.nfseEvent("101101", KEY_OF_E1, E1, "2026-11-20T10:00:00-03:00"));

        assertThat(envelope.kind()).isEqualTo(FiscalXmlKind.EVENT);
        assertThat(envelope.accessKey()).isEqualTo(KEY_OF_E1).hasSize(50);
        assertThat(envelope.participants()).containsExactly(E1);
        assertThat(envelope.reference()).isEqualTo(OffsetDateTime.parse("2026-11-20T10:00:00-03:00").toInstant());
        assertThat(envelope.keyIssuerCnpj()).isEqualTo(E1);
        assertThat(envelope.rootElement()).isEqualTo("evento");
    }

    @Test
    void theCancellationGoesToTheCompanyOfItsAuthor() {
        NsuRouting.Decision decision = route(NsuXmls.nfseEvent("101101", KEY_OF_E1, E1, "2026-11-20T10:00:00-03:00"), Set.of());
        assertThat(decision.outcome()).isEqualTo(NsuRouting.Outcome.EVENT);
        assertThat(decision.companies()).containsExactly(COMPANY_1);
    }

    @Test
    void theSubstitutionGoesToTheIssuerInTheKeyAndToTheTakerThatHoldsTheNote() {
        // the author is outside the firm (a CPF), the key's issuer is E1 and E2 already has the note as taker
        NsuRouting.Decision decision = route(NsuXmls.nfseEvent("105102", KEY_OF_E1, "12345678909", "2026-11-20T10:00:00-03:00"),
                Set.of(COMPANY_2));
        assertThat(decision.outcome()).isEqualTo(NsuRouting.Outcome.EVENT);
        assertThat(decision.companies()).containsExactlyInAnyOrder(COMPANY_1, COMPANY_2);
    }

    @Test
    void anEventOfSomebodyWhoIsNoClientIsDiscardedInMemory() {
        // P-NSU-09 / NSU-RN-36: nothing in the firm matches - no row, only the unmatched count
        NsuRouting.Decision decision = route(NsuXmls.nfseEvent("101101", KEY_OF_OUTSIDER, OUTSIDER, "2026-11-20T10:00:00-03:00"),
                Set.of());
        assertThat(decision.outcome()).isEqualTo(NsuRouting.Outcome.UNMATCHED);
        assertThat(decision.companies()).isEmpty();
        assertThat(decision.failure()).isNull();
    }

    @Test
    void anOldCancellationOnlyReachesTheHoldersAndWithNoneIsDiscarded() {
        byte[] old = NsuXmls.nfseEvent("101101", KEY_OF_E1, E1, "2026-09-20T10:00:00-03:00");
        assertThat(route(old, Set.of(COMPANY_1))).isEqualTo(new NsuRouting.Decision(NsuRouting.Outcome.OLD_EVENT, Set.of(COMPANY_1)));
        assertThat(route(old, Set.of()).outcome()).isEqualTo(NsuRouting.Outcome.TOO_OLD);
    }

    @Test
    void anEventWithoutTheKeyOrTheDateHasTheReasonOfAnEventNotNfseUnparsed() {
        String withoutKey = new String(NsuXmls.nfseEvent("101101", KEY_OF_E1, E1, "2026-11-20T10:00:00-03:00"), StandardCharsets.UTF_8)
                .replace("<chNFSe>" + KEY_OF_E1 + "</chNFSe>", "");
        NsuRouting.Decision keyless = route(withoutKey.getBytes(StandardCharsets.UTF_8), Set.of());
        assertThat(keyless.outcome()).isEqualTo(NsuRouting.Outcome.UNREADABLE);
        assertThat(keyless.failure().reason()).isEqualTo(ReadFailureReason.EVENT_WITHOUT_KEY);
        assertThat(keyless.failure().rootElement()).isEqualTo("evento");
        assertThat(keyless.failure().rootNamespace()).isEqualTo("http://www.sped.fazenda.gov.br/nfse");

        String withoutDate = new String(NsuXmls.nfseEvent("101101", KEY_OF_E1, E1, "2026-11-20T10:00:00-03:00"), StandardCharsets.UTF_8)
                .replace("<dhEvento>2026-11-20T10:00:00-03:00</dhEvento>", "")
                .replace("<dhProc>2026-11-20T10:00:00-03:00</dhProc>", "");
        assertThat(route(withoutDate.getBytes(StandardCharsets.UTF_8), Set.of()).failure().reason())
                .isEqualTo(ReadFailureReason.EVENT_WITHOUT_DATE);
    }

    @Test
    void theNoteItselfIsStillAStoredNfseAndAnEventOfAnotherNamespaceIsUntouched() {
        assertThat(route(NsuXmls.nfse(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 101), Set.of()).outcome())
                .isEqualTo(NsuRouting.Outcome.STORE);
        assertThat(reader.read(NsuXmls.nfse(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 101)).accessKey()).isEqualTo(KEY_OF_E1);
        // an NF-e event keeps its own reading
        assertThat(reader.read(NsuXmls.cancellation(NsuXmls.key(E1, "2611", "55", 1), E1, "2026-11-20T10:00:00-03:00")).kind())
                .isEqualTo(FiscalXmlKind.EVENT);
    }

    @Test
    void aKeyOfTheNationalNfseIssuedByACpfGivesNoIssuerCnpj() {
        String cpfKey = "2611606" + "2" + "1" + "00012345678909" + String.format("%013d", 1) + "2611" + "123456789" + "0";
        FiscalXmlEnvelope envelope = reader.read(NsuXmls.nfseEvent("101101", cpfKey, "12345678909", "2026-11-20T10:00:00-03:00"));
        assertThat(envelope.kind()).isEqualTo(FiscalXmlKind.EVENT);
        assertThat(envelope.keyIssuerCnpj()).isNull();
    }
}
