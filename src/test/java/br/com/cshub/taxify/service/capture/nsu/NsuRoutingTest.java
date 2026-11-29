package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.NsuReach;
import br.com.cshub.taxify.enumerated.FiscalXmlKind;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelope;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelopeReader;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.E2;
import static br.com.cshub.taxify.support.NsuXmls.E3;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;

/** NSU-RN-03, 04, 23, 25 and 36 on fictitious XMLs (CA-NSU-02, 03, 04, 20, 21; CT-NSU-15, 18, 19, 20). */
class NsuRoutingTest {

    private static final NsuReach REACH = NsuReach.of(LocalDate.of(2026, 11, 27), 1, ZoneId.of("America/Recife"));
    private static final UUID COMPANY_1 = UUID.randomUUID();
    private static final UUID COMPANY_2 = UUID.randomUUID();
    private static final UUID COMPANY_3 = UUID.randomUUID();

    private final FiscalXmlEnvelopeReader reader = new FiscalXmlEnvelopeReader();
    private final NsuRouting.FirmCompanies firm = new NsuRouting.FirmCompanies().add(E1, COMPANY_1).add(E2, COMPANY_2)
            .add(E3, COMPANY_3);

    private NsuRouting.Decision route(byte[] xml, Set<UUID> holders) {
        return NsuRouting.route(reader.read(xml), REACH, firm, holders);
    }

    @Test
    void aNoteBetweenTwoCompaniesOfTheFirmGoesToBoth() {
        NsuRouting.Decision decision = route(NsuXmls.nfe(E1, E2, "2026-11-10T10:00:00-03:00", 1), Set.of());
        assertThat(decision.outcome()).isEqualTo(NsuRouting.Outcome.STORE);
        assertThat(decision.companies()).containsExactlyInAnyOrder(COMPANY_1, COMPANY_2);
    }

    @Test
    void aNoteOfNobodyInTheFirmIsUnmatchedAndAutXmlDoesNotCount() {
        // the fixture puts OTHER in autXML: it never matches (NSU-RN-03)
        NsuRouting.Decision decision = route(NsuXmls.nfe(OUTSIDER, NsuXmls.OTHER, "2026-11-10T10:00:00-03:00", 2), Set.of());
        assertThat(decision.outcome()).isEqualTo(NsuRouting.Outcome.UNMATCHED);
        assertThat(decision.companies()).isEmpty();
    }

    @Test
    void anNfceGoesToItsIssuer() {
        FiscalXmlEnvelope envelope = reader.read(NsuXmls.nfe("65", E1, null, "2026-11-10T10:00:00-03:00", 3, "5102", "50.00"));
        assertThat(envelope.kind()).isEqualTo(FiscalXmlKind.NFCE);
        assertThat(NsuRouting.route(envelope, REACH, firm, Set.of()).companies()).containsExactly(COMPANY_1);
    }

    @Test
    void aCfeAndAnotherModelAreOnlyCounted() {
        assertThat(route(NsuXmls.cfe(), Set.of()).outcome()).isEqualTo(NsuRouting.Outcome.CFE);
        byte[] cteOs = NsuXmls.cte("67", E2, E1, E3, "3", null, "2026-11-10T10:00:00-03:00", 9, List.of());
        assertThat(route(cteOs, Set.of()).outcome()).isEqualTo(NsuRouting.Outcome.UNSUPPORTED_CTE_OS);
        // another model (58) stays plain UNSUPPORTED
        byte[] other = NsuXmls.nfe("58", E1, E2, "2026-11-10T10:00:00-03:00", 10, "5102", "10.00");
        assertThat(route(other, Set.of()).outcome()).isEqualTo(NsuRouting.Outcome.UNSUPPORTED);
        assertThat(route("not xml".getBytes(StandardCharsets.UTF_8), Set.of()).outcome()).isEqualTo(NsuRouting.Outcome.UNREADABLE);
    }

    @Test
    void aCteGoesToEveryCompanyInItsGroupsIncludingToma4() {
        byte[] cte = NsuXmls.cte("57", E2, OUTSIDER, NsuXmls.OTHER, null, E3, "2026-11-10T10:00:00-03:00", 10, List.of());
        NsuRouting.Decision decision = route(cte, Set.of());
        assertThat(decision.outcome()).isEqualTo(NsuRouting.Outcome.STORE);
        assertThat(decision.companies()).containsExactlyInAnyOrder(COMPANY_2, COMPANY_3);
    }

    @Test
    void aNoteIssuedBeforeTheLimitIsDiscardedByItsIssueDateNotByItsAuthorization() {
        // CA-NSU-20 / CT-NSU-19 / CT-NSU-20
        assertThat(route(NsuXmls.nfe(E1, E2, "2026-09-15T10:00:00-03:00", 4), Set.of()).outcome())
                .isEqualTo(NsuRouting.Outcome.TOO_OLD);
        assertThat(route(NsuXmls.nfe(E1, E2, "2026-09-30T23:59:00-03:00", 5), Set.of()).outcome())
                .isEqualTo(NsuRouting.Outcome.TOO_OLD);
        assertThat(route(NsuXmls.nfe(E1, E2, "2026-10-01T00:00:00-03:00", 6), Set.of()).outcome())
                .isEqualTo(NsuRouting.Outcome.STORE);
    }

    @Test
    void anOldEventIsAppliedOnlyToTheCompaniesThatHoldTheNote() {
        // CT-NSU-18: K1 (September, stored in E1) is applied; K9 (September, not in Taxify) is discarded
        String k1 = NsuXmls.key(E1, "2609", "55", 1);
        NsuRouting.Decision applied = route(NsuXmls.cancellation(k1, E1, "2026-09-20T10:00:00-03:00"), Set.of(COMPANY_1));
        assertThat(applied.outcome()).isEqualTo(NsuRouting.Outcome.OLD_EVENT);
        assertThat(applied.companies()).containsExactly(COMPANY_1);
        String k9 = NsuXmls.key(E1, "2609", "55", 9);
        assertThat(route(NsuXmls.cancellation(k9, E1, "2026-09-20T10:00:00-03:00"), Set.of()).outcome())
                .isEqualTo(NsuRouting.Outcome.TOO_OLD);
    }

    @Test
    void aRecentEventGoesToItsAuthorTheIssuerOfTheKeyAndTheHolders() {
        String key = NsuXmls.key(E1, "2611", "55", 7);
        NsuRouting.Decision decision = route(NsuXmls.cancellation(key, OUTSIDER, "2026-11-20T10:00:00-03:00"), Set.of(COMPANY_2));
        assertThat(decision.outcome()).isEqualTo(NsuRouting.Outcome.EVENT);
        assertThat(decision.companies()).containsExactlyInAnyOrder(COMPANY_1, COMPANY_2);
    }

    @Test
    void theEnvelopeReadsTheReferenceInstantWithItsOffset() {
        FiscalXmlEnvelope envelope = reader.read(NsuXmls.nfe(E1, E2, "2026-10-01T00:00:00-03:00", 8));
        assertThat(envelope.reference()).isEqualTo(OffsetDateTime.parse("2026-10-01T03:00:00Z").toInstant());
        assertThat(envelope.keyIssuerCnpj()).isEqualTo(E1);
        assertThat(envelope.participants()).containsExactlyInAnyOrder(E1, E2);
    }

    @Test
    void aDoctypeIsRefusedAndNothingIsLeaked() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<nfeProc><NFe><infNFe Id=\"NFe1\"><ide><mod>55</mod></ide><emit><CNPJ>&e;</CNPJ></emit></infNFe></NFe></nfeProc>";
        assertThat(reader.read(xxe.getBytes(StandardCharsets.UTF_8))).isEqualTo(FiscalXmlEnvelope.UNREADABLE);
    }
}
