package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.enumerated.CaptureChannel;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureSituation;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.DirectFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.Reason;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.SiegFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.StageFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.Verdict;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Canal sem certificado é "Não configurado", não erro (spec 2026-11-28, CNC-RN-01 a 06), com os números da spec: hoje é
 * 28/11/2026 10:00 em Recife. Puro, sem banco.
 */
class CaptureNotConfiguredRulesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 10, 0);
    private static final LocalDate TODAY = NOW.toLocalDate();
    private static final CaptureSituationRules.Clock CLOCK = new CaptureSituationRules.Clock(NOW, TODAY, 24, 3);
    private static final LocalDate VALID_2027 = LocalDate.of(2027, 3, 15);

    // ------------------------------------------------------------------ builders

    /** SEFAZ or ADN in the plan, with CNPJ and UF; the certificate, the control row and the stage as given. */
    private static DirectFacts direct(CaptureChannel channel, boolean certificate, LocalDate validUntil, String lastStatus,
                                      StageFacts stage) {
        LocalDateTime lastRunAt = lastStatus == null ? null : NOW.minusMinutes(40);
        return new DirectFacts(channel, true, true, true, false, true, false, certificate, validUntil, lastRunAt != null,
                lastRunAt, lastStatus, stage);
    }

    private static StageFacts open(CaptureStage stage, CaptureFailureCode code) {
        return new StageFacts(stage, true, NOW.minusMinutes(40), null, NOW.minusMinutes(40), code, null, null, null, 4);
    }

    private static SiegFacts siegUpToDate() {
        return new SiegFacts(true, true, true, NOW.minusMinutes(30), 40, 40, NOW.withHour(8), 12, 12, NOW.withHour(8), TODAY,
                TODAY, TODAY, null, null, null, null, null, null, Map.of(), 3);
    }

    private static Verdict verdict(CaptureSituation situation, String key) {
        return new Verdict(situation, key == null ? null : new Reason(key), null);
    }

    private static final Verdict NOT_CONFIGURED = verdict(CaptureSituation.NOT_CONFIGURED, CaptureSituationRules.CERTIFICATE_MISSING);
    private static final Verdict OUT_OF_PLAN = verdict(CaptureSituation.FORA_DO_PLANO, "capture.reason.adn.not.in.plan");

    // ------------------------------------------------------------------ CNC-RN-01

    @Test
    void notConfiguredIsNeverAttentionAndSortsWithOutOfPlan() {
        assertThat(CaptureSituation.NOT_CONFIGURED.severity()).isEqualTo(-1).isEqualTo(CaptureSituation.FORA_DO_PLANO.severity());
        assertThat(CaptureSituation.NOT_CONFIGURED.needsAttention()).isFalse();
    }

    // ------------------------------------------------------------------ CNC-RN-02 / CNC-RN-03

    /** CA-01: SEFAZ (and ADN) in the plan, no certificate of the company nor of the head office. */
    @Test
    void withoutCertificateTheChannelIsNotConfigured() {
        for (CaptureChannel channel : new CaptureChannel[]{CaptureChannel.SEFAZ, CaptureChannel.ADN}) {
            Verdict verdict = CaptureSituationRules.direct(direct(channel, false, null, null, null), CLOCK);
            assertThat(verdict.situation()).as(channel.name()).isEqualTo(CaptureSituation.NOT_CONFIGURED);
            assertThat(verdict.failureCode()).isNull();
            assertThat(verdict.reason().key()).isEqualTo("capture.reason.certificate.missing");
            assertThat(verdict.reason().args()).isEmpty();
        }
        // the routines keep recording CERT_MISSING each round (P-01): still not configured, never COM_ERRO
        Verdict recorded = CaptureSituationRules.direct(direct(CaptureChannel.SEFAZ, false, null, "ERRO",
                open(CaptureStage.SEFAZ_DIST, CaptureFailureCode.CERT_MISSING)), CLOCK);
        assertThat(recorded.situation()).isEqualTo(CaptureSituation.NOT_CONFIGURED);
        assertThat(recorded.failureCode()).isNull();
        assertThat(CaptureSituationRules.hidesOpenStageFailure(recorded)).isTrue();
    }

    /** CNC-RN-02: blocked, out of the plan and the UF not covered come before the certificate. */
    @Test
    void theOrderBeforeTheCertificateCheckIsKept() {
        DirectFacts blocked = new DirectFacts(CaptureChannel.SEFAZ, false, true, true, false, true, false, false, null, false,
                null, null, null);
        assertThat(CaptureSituationRules.direct(blocked, CLOCK).situation()).isEqualTo(CaptureSituation.BLOQUEADA);
        DirectFacts outOfPlan = new DirectFacts(CaptureChannel.ADN, true, false, true, false, true, false, false, null, false,
                null, null, null);
        assertThat(CaptureSituationRules.direct(outOfPlan, CLOCK).situation()).isEqualTo(CaptureSituation.FORA_DO_PLANO);
        DirectFacts ufNotCovered = new DirectFacts(CaptureChannel.SEFAZ, true, true, true, false, false, false, false, null,
                false, null, null, null);
        assertThat(CaptureSituationRules.direct(ufNotCovered, CLOCK).situation()).isEqualTo(CaptureSituation.FORA_DO_PLANO);
    }

    /** 2026-11-30: no CNPJ (individual) is not applicable; no UF is an incomplete registration - neither is an error. */
    @Test
    void companyWithoutCnpjOrUfIsNotAnError() {
        DirectFacts noCnpj = new DirectFacts(CaptureChannel.SEFAZ, true, true, true, false, true, true, false, null, false, null,
                null, null, true);
        Verdict verdict = CaptureSituationRules.direct(noCnpj, CLOCK);
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.NOT_APPLICABLE);
        assertThat(verdict.failureCode()).isNull();
        assertThat(verdict.reason().key()).isEqualTo("capture.reason.cnpj.required");
        DirectFacts noCnpjAdn = new DirectFacts(CaptureChannel.ADN, true, true, true, false, true, true, false, null, false, null,
                null, null, true);
        assertThat(CaptureSituationRules.direct(noCnpjAdn, CLOCK).situation()).isEqualTo(CaptureSituation.NOT_APPLICABLE);
        DirectFacts noUf = new DirectFacts(CaptureChannel.SEFAZ, true, true, true, true, false, false, false, null, false, null,
                null, null);
        Verdict incomplete = CaptureSituationRules.direct(noUf, CLOCK);
        assertThat(incomplete.situation()).isEqualTo(CaptureSituation.INCOMPLETE_REGISTRATION);
        assertThat(incomplete.reason().key()).isEqualTo("capture.reason.registration.uf.missing");
        assertThat(incomplete.failureCode()).isNull();
        // the company: the individual's channels are set aside, the incomplete registration shows over EM_DIA
        Verdict ok = Verdict.of(CaptureSituation.EM_DIA, null);
        assertThat(CaptureSituationRules.company(true, ok, incomplete).situation()).isEqualTo(CaptureSituation.INCOMPLETE_REGISTRATION);
        assertThat(CaptureSituationRules.company(true, ok, CaptureSituationRules.direct(noCnpj, CLOCK)).situation())
                .isEqualTo(CaptureSituation.EM_DIA);
        assertThat(CaptureSituationRules.company(true, Verdict.of(CaptureSituation.COM_ERRO, null), incomplete).situation())
                .isEqualTo(CaptureSituation.COM_ERRO);
    }

    /** PJ without a document (or a malformed one) is NOT an individual: incomplete registration, never "not applicable". */
    @Test
    void companyWithoutDocumentOrWithAnInvalidOneIsAnIncompleteRegistration() {
        for (CaptureChannel channel : new CaptureChannel[]{CaptureChannel.SEFAZ, CaptureChannel.ADN, CaptureChannel.SEFAZ_CTE}) {
            DirectFacts noDocument = new DirectFacts(channel, true, true, true, false, true, true, false, null, false, null, null,
                    null, false);
            Verdict verdict = CaptureSituationRules.direct(noDocument, CLOCK);
            assertThat(verdict.situation()).isEqualTo(CaptureSituation.INCOMPLETE_REGISTRATION);
            assertThat(verdict.reason().key()).isEqualTo("capture.reason.registration.cnpj.missing");
            assertThat(verdict.failureCode()).isNull();
        }
        // the old constructor (no individual fact) behaves the same
        DirectFacts legacy = new DirectFacts(CaptureChannel.ADN, true, true, true, false, true, true, false, null, false, null, null, null);
        assertThat(CaptureSituationRules.direct(legacy, CLOCK).situation()).isNotEqualTo(CaptureSituation.NOT_APPLICABLE);
    }

    /** CA-04: the head office's certificate ended on 10/11/2026, today is 28/11/2026. */
    @Test
    void expiredCertificateIsStillAnErrorWithTheDate() {
        LocalDate ended = LocalDate.of(2026, 11, 10);
        for (CaptureChannel channel : new CaptureChannel[]{CaptureChannel.SEFAZ, CaptureChannel.ADN}) {
            Verdict verdict = CaptureSituationRules.direct(direct(channel, true, ended, "ERRO",
                    open(channel == CaptureChannel.SEFAZ ? CaptureStage.SEFAZ_DIST : CaptureStage.NFSE_ADN,
                            CaptureFailureCode.CERT_EXPIRED)), CLOCK);
            assertThat(verdict.situation()).as(channel.name()).isEqualTo(CaptureSituation.COM_ERRO);
            assertThat(verdict.failureCode()).isEqualTo(CaptureFailureCode.CERT_EXPIRED);
            assertThat(verdict.reason().key()).isEqualTo("capture.failure.CERT_EXPIRED");
            assertThat(verdict.reason().args()).containsExactly(ended);
            assertThat(CaptureSituationRules.hidesOpenStageFailure(verdict)).isFalse();
        }
    }

    /** CT-03: the company's own certificate ended on 27/11/2026 - an error, not a missing certificate. */
    @Test
    void ownCertificateEndedYesterdayIsAnError() {
        Verdict verdict = CaptureSituationRules.direct(direct(CaptureChannel.SEFAZ, true, LocalDate.of(2026, 11, 27), null, null),
                CLOCK);
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(verdict.failureCode()).isEqualTo(CaptureFailureCode.CERT_EXPIRED);
    }

    /** CNC-RN-03: a rejection, a timeout or an invalid certificate with a valid one present stay as they are. */
    @Test
    void realFailuresStayErrors() {
        for (CaptureFailureCode code : new CaptureFailureCode[]{CaptureFailureCode.SEFAZ_REJECTED, CaptureFailureCode.CERT_INVALID,
                CaptureFailureCode.CERT_FILE_MISSING}) {
            Verdict verdict = CaptureSituationRules.direct(direct(CaptureChannel.SEFAZ, true, VALID_2027, "ERRO",
                    open(CaptureStage.SEFAZ_DIST, code)), CLOCK);
            assertThat(verdict.situation()).as(code.name()).isEqualTo(CaptureSituation.COM_ERRO);
            assertThat(verdict.failureCode()).isEqualTo(code);
        }
        Verdict legacy = CaptureSituationRules.direct(direct(CaptureChannel.ADN, true, VALID_2027, "ERRO", null), CLOCK);
        assertThat(legacy.failureCode()).isEqualTo(CaptureFailureCode.LEGACY_ERROR);
    }

    // ------------------------------------------------------------------ CNC-RN-05 / CNC-RN-06

    /** CA-06: SEFAZ_DIST open with CERT_MISSING, then a certificate valid until 2027 arrives. */
    @Test
    void certificateReceivedAfterCertMissingIsNeverAttempted() {
        for (CaptureChannel channel : new CaptureChannel[]{CaptureChannel.SEFAZ, CaptureChannel.ADN}) {
            CaptureStage stage = channel == CaptureChannel.SEFAZ ? CaptureStage.SEFAZ_DIST : CaptureStage.NFSE_ADN;
            Verdict verdict = CaptureSituationRules.direct(direct(channel, true, VALID_2027, "ERRO",
                    open(stage, CaptureFailureCode.CERT_MISSING)), CLOCK);
            assertThat(verdict.situation()).as(channel.name()).isEqualTo(CaptureSituation.NUNCA_TENTADA);
            assertThat(verdict.reason().key()).isEqualTo("capture.reason.direct.certificate.received");
            assertThat(verdict.failureCode()).isNull();
            assertThat(CaptureSituationRules.hidesOpenStageFailure(verdict)).isTrue();
        }
        // a renewed certificate after CERT_EXPIRED, and a certificate without a date
        assertThat(CaptureSituationRules.direct(direct(CaptureChannel.SEFAZ, true, VALID_2027, "ERRO",
                open(CaptureStage.SEFAZ_DIST, CaptureFailureCode.CERT_EXPIRED)), CLOCK).situation())
                .isEqualTo(CaptureSituation.NUNCA_TENTADA);
        assertThat(CaptureSituationRules.direct(direct(CaptureChannel.SEFAZ, true, null, "ERRO",
                open(CaptureStage.SEFAZ_DIST, CaptureFailureCode.CERT_MISSING)), CLOCK).situation())
                .isEqualTo(CaptureSituation.NUNCA_TENTADA);
        // valid until tomorrow is "after today"
        assertThat(CaptureSituationRules.direct(direct(CaptureChannel.SEFAZ, true, TODAY.plusDays(1), "ERRO",
                open(CaptureStage.SEFAZ_DIST, CaptureFailureCode.CERT_EXPIRED)), CLOCK).situation())
                .isEqualTo(CaptureSituation.NUNCA_TENTADA);
    }

    /** CT-04: valid until 28/11/2026 (today) and the stage open with CERT_EXPIRED - not old ("after today" is strict). */
    @Test
    void certificateEndingTodayDoesNotMakeTheFailureOld() {
        Verdict verdict = CaptureSituationRules.direct(direct(CaptureChannel.SEFAZ, true, TODAY, "ERRO",
                open(CaptureStage.SEFAZ_DIST, CaptureFailureCode.CERT_EXPIRED)), CLOCK);
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(verdict.failureCode()).isEqualTo(CaptureFailureCode.CERT_EXPIRED);
        assertThat(verdict.reason().args()).containsExactly(TODAY);
        assertThat(CaptureSituationRules.hidesOpenStageFailure(verdict)).isFalse();
    }

    @Test
    void aRunAfterTheCertificateFollowsTheUsualRules() {
        StageFacts success = new StageFacts(CaptureStage.SEFAZ_DIST, false, NOW.minusMinutes(20), NOW.minusMinutes(20),
                NOW.minusHours(5), CaptureFailureCode.CERT_MISSING, null, null, null, 0);
        DirectFacts facts = new DirectFacts(CaptureChannel.SEFAZ, true, true, true, false, true, false, true, VALID_2027, true,
                NOW.minusMinutes(20), "OK", success);
        Verdict verdict = CaptureSituationRules.direct(facts, CLOCK);
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.EM_DIA);
        assertThat(CaptureSituationRules.hidesOpenStageFailure(verdict)).isFalse();
    }

    // ------------------------------------------------------------------ CNC-RN-04

    /** CA-02: SIEG up to date, SEFAZ and ADN not configured = up to date. */
    @Test
    void notConfiguredChannelsDoNotPullTheCompanyDown() {
        Verdict sieg = CaptureSituationRules.sieg(siegUpToDate(), CLOCK);
        assertThat(sieg.situation()).isEqualTo(CaptureSituation.EM_DIA);
        assertThat(CaptureSituationRules.company(true, sieg, NOT_CONFIGURED, NOT_CONFIGURED).situation())
                .isEqualTo(CaptureSituation.EM_DIA);
        Verdict never = verdict(CaptureSituation.NUNCA_TENTADA, "capture.reason.never.attempted.no.position");
        assertThat(CaptureSituationRules.company(true, never, NOT_CONFIGURED, NOT_CONFIGURED).situation())
                .isEqualTo(CaptureSituation.NUNCA_TENTADA);
    }

    /** CA-03: SIEG with error (SIEG_AUTH), SEFAZ and ADN not configured = the SIEG's error and reason. */
    @Test
    void siegErrorStillWins() {
        Verdict siegError = new Verdict(CaptureSituation.COM_ERRO, new Reason("capture.failure.SIEG_AUTH", "401"),
                CaptureFailureCode.SIEG_AUTH);
        Verdict company = CaptureSituationRules.company(true, siegError, NOT_CONFIGURED, NOT_CONFIGURED);
        assertThat(company).isSameAs(siegError);
    }

    /** CA-05: SIEG out of the plan, SEFAZ not configured, ADN out of the plan = not configured, with its own reason. */
    @Test
    void noChannelLeftWithOneNotConfiguredIsNotConfigured() {
        Verdict company = CaptureSituationRules.company(true, OUT_OF_PLAN, NOT_CONFIGURED, OUT_OF_PLAN);
        assertThat(company.situation()).isEqualTo(CaptureSituation.NOT_CONFIGURED);
        assertThat(company.reason().key()).isEqualTo("capture.reason.no.channel.configured");
        // every channel out of the plan is still out of the plan; a blocked firm is still blocked
        assertThat(CaptureSituationRules.company(true, OUT_OF_PLAN, OUT_OF_PLAN, OUT_OF_PLAN).situation())
                .isEqualTo(CaptureSituation.FORA_DO_PLANO);
        assertThat(CaptureSituationRules.company(false, OUT_OF_PLAN, NOT_CONFIGURED, NOT_CONFIGURED).situation())
                .isEqualTo(CaptureSituation.BLOQUEADA);
    }

    /** CA-09: with tipo=NFSE, a company whose only problem is the ADN not configured is not listed. */
    @Test
    void adnNotConfiguredIsNotAnNfseProblem() {
        assertThat(CaptureSituationRules.serviceInvoicesNeedAttention(siegUpToDate(), NOT_CONFIGURED, CLOCK)).isFalse();
        Verdict adnError = new Verdict(CaptureSituation.COM_ERRO, null, CaptureFailureCode.ADN_REJECTED);
        assertThat(CaptureSituationRules.serviceInvoicesNeedAttention(siegUpToDate(), adnError, CLOCK)).isTrue();
    }
}
