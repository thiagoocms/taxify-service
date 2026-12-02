package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureSituation;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.CaptureBasis;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.CaptureBasis.NsuProblem;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.SiegFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.StageFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.Verdict;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 2026-12-02 (ATR-RN-01 to 05, 07; CT-01 to 14, 18): the SIEG "late" by basis. Now = 02/12/2026 10:00 (Recife). Pure.
 */
class CaptureLateByCaptureRulesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0);
    private static final CaptureSituationRules.Clock CLOCK = new CaptureSituationRules.Clock(NOW, NOW.toLocalDate(), 24, 3);
    private static final CaptureSituationRules.TransientTolerance TOLERANCE = CaptureSituationRules.TransientTolerance.NONE;

    private static SiegFacts facts(LocalDateTime verifiedAt, LocalDate sweep, Map<CaptureStage, StageFacts> stages) {
        return new SiegFacts(true, true, true, NOW.minusMinutes(30), 10, 10, verifiedAt, 5, 5, verifiedAt, sweep, sweep, sweep,
                null, null, null, null, null, null, stages, 3);
    }

    private static SiegFacts verified(LocalDateTime verifiedAt) {
        return facts(verifiedAt, NOW.toLocalDate(), Map.of());
    }

    private static CaptureBasis nsu(NsuProblem problem, boolean countExpected) {
        return CaptureBasis.nsu(problem, 6, LocalDateTime.of(2026, 12, 2, 7, 30), countExpected, 48);
    }

    private static Verdict sieg(SiegFacts facts, CaptureBasis basis) {
        return CaptureSituationRules.sieg(facts, CLOCK, TOLERANCE, null, basis);
    }

    @Test
    void nsuBasisIgnoresA27HourOldCountAndShowsItAsInformationOnly() { // CT-01 / CA-ATR-01
        Verdict verdict = sieg(verified(NOW.minusHours(27)), nsu(NsuProblem.NONE, true));
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.EM_DIA);
    }

    @Test
    void sameCaseWithTheKeyOffIsLate() { // CT-18 / CA-ATR-12
        Verdict verdict = sieg(verified(NOW.minusHours(27)), null);
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.ATRASADA);
        assertThat(verdict.reason().key()).isEqualTo("capture.reason.verification.late");
    }

    @Test
    void stoppedNsuIsLateWithTheLastUpToDateTime() { // CT-02 / CA-ATR-02
        Verdict verdict = sieg(verified(NOW.minusHours(1)), nsu(NsuProblem.STALE, true));
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.ATRASADA);
        assertThat(verdict.reason().key()).isEqualTo("capture.reason.nsu.stale");
        assertThat(verdict.reason().args()).containsExactly(LocalDateTime.of(2026, 12, 2, 7, 30));
    }

    @Test
    void keyProblemAndFailuresInARowAreErrorsWithoutAFailureCode() { // CA-ATR-03
        Verdict key = sieg(verified(NOW.minusHours(1)), nsu(NsuProblem.CREDENTIAL, true));
        assertThat(key.situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(key.reason().key()).isEqualTo("capture.reason.nsu.credential");
        assertThat(key.failureCode()).isNull();
        Verdict failing = sieg(verified(NOW.minusHours(1)), nsu(NsuProblem.FAILING, true));
        assertThat(failing.situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(failing.reason().key()).isEqualTo("capture.reason.nsu.failing");
        assertThat(failing.reason().args()).containsExactly(6);
    }

    @Test
    void anOpenStageFailureComesBeforeTheNsuProblem() { // CT-11
        StageFacts stage = new StageFacts(CaptureStage.SIEG_RECEIVED, true, NOW.minusHours(1), null, NOW.minusHours(1),
                CaptureFailureCode.SIEG_AUTH, "401", null, null, 1);
        Verdict verdict = sieg(facts(NOW.minusHours(1), NOW.toLocalDate(), Map.of(CaptureStage.SIEG_RECEIVED, stage)),
                nsu(NsuProblem.STALE, true));
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(verdict.failureCode()).isEqualTo(CaptureFailureCode.SIEG_AUTH);
    }

    @Test
    void blockedFirmComesFirst() { // CT-12
        SiegFacts blocked = new SiegFacts(false, true, true, NOW, 0, 0, null, null, null, null, null, null, null, null, null,
                null, null, null, null, Map.of(), 1);
        assertThat(sieg(blocked, nsu(NsuProblem.STALE, true)).situation()).isEqualTo(CaptureSituation.BLOQUEADA);
    }

    @Test
    void theCountCeilingIsStrictlyAfter48Hours() { // CT-03 / CA-ATR-06
        assertThat(sieg(verified(NOW.minusHours(48)), nsu(NsuProblem.NONE, true)).situation()).isEqualTo(CaptureSituation.EM_DIA);
        Verdict late = sieg(verified(NOW.minusHours(48).minusMinutes(1)), nsu(NsuProblem.NONE, true));
        assertThat(late.situation()).isEqualTo(CaptureSituation.ATRASADA);
        assertThat(late.reason().key()).isEqualTo("capture.reason.count.late");
        assertThat(late.reason().args()).containsExactly(48L);
        assertThat(sieg(verified(NOW.minusHours(49)), nsu(NsuProblem.NONE, true)).reason().args()).containsExactly(49L);
    }

    @Test
    void withoutAnExpectedCountThereIsNoCeiling() { // CT-04 / CA-ATR-06 (modo NSU, sentinela desligada)
        assertThat(sieg(verified(null), nsu(NsuProblem.NONE, false)).situation()).isEqualTo(CaptureSituation.EM_DIA);
        assertThat(sieg(verified(NOW.minusDays(10)), nsu(NsuProblem.NONE, false)).situation()).isEqualTo(CaptureSituation.EM_DIA);
    }

    @Test
    void anExpectedCountNeverTakenIsLate() { // CT-05
        Verdict verdict = sieg(verified(null), nsu(NsuProblem.NONE, true));
        assertThat(verdict.situation()).isEqualTo(CaptureSituation.ATRASADA);
        assertThat(verdict.reason().key()).isEqualTo("capture.reason.count.never");
    }

    @Test
    void nsuBasisDoesNotWaitForTheEventSweep() {
        SiegFacts neverSwept = facts(NOW.minusHours(2), null, Map.of());
        assertThat(sieg(neverSwept, nsu(NsuProblem.NONE, true)).situation()).isEqualTo(CaptureSituation.EM_DIA);
        assertThat(sieg(neverSwept, CaptureBasis.period(1440)).situation()).isEqualTo(CaptureSituation.ATRASADA);
    }

    @Test
    void periodBasisFollowsTheQueueLimit() { // CT-06 / CA-ATR-07: 1.875 min = 31 h 15 min
        CaptureBasis period = CaptureBasis.period(1875);
        assertThat(sieg(verified(NOW.minusHours(31)), period).situation()).isEqualTo(CaptureSituation.EM_DIA);
        Verdict late = sieg(verified(NOW.minusHours(32)), period);
        assertThat(late.situation()).isEqualTo(CaptureSituation.ATRASADA);
        assertThat(late.reason().key()).isEqualTo("capture.reason.verification.late");
        assertThat(late.reason().args()).containsExactly(32L);
    }

    @Test
    void periodBasisNeverVerifiedIsLate() {
        assertThat(sieg(verified(null), CaptureBasis.period(1875)).reason().key()).isEqualTo("capture.reason.never.verified");
    }

    @Test
    void periodBasisWithoutALimitFallsBackToTheMeta() { // CT-07 / CT-08
        CaptureBasis meta = CaptureBasis.period(0);
        assertThat(sieg(verified(NOW.minusHours(24)), meta).situation()).isEqualTo(CaptureSituation.EM_DIA);
        assertThat(sieg(verified(NOW.minusHours(25)), meta).situation()).isEqualTo(CaptureSituation.ATRASADA);
    }

    // ------------------------------------------------------------------ the "tipo" filter (ATR-RN-07, CA-ATR-10)

    @Test
    void filterFollowsTheNsuBasis() {
        SiegFacts facts = verified(NOW.minusHours(27));
        assertThat(CaptureSituationRules.sideNeedsAttention(facts, false, CLOCK, nsu(NsuProblem.NONE, true))).isFalse();
        assertThat(CaptureSituationRules.sideNeedsAttention(facts, false, CLOCK, null)).isTrue();
        assertThat(CaptureSituationRules.sideNeedsAttention(facts, false, CLOCK, nsu(NsuProblem.STALE, true))).isTrue();
        assertThat(CaptureSituationRules.sideNeedsAttention(verified(NOW.minusHours(49)), true, CLOCK, nsu(NsuProblem.NONE, true))).isTrue();
        assertThat(CaptureSituationRules.sideNeedsAttention(verified(NOW.minusDays(9)), true, CLOCK, nsu(NsuProblem.NONE, false))).isFalse();
    }

    @Test
    void filterOfEventsAndServiceInvoicesIgnoresTheSweepOnlyWithTheNsu() {
        SiegFacts neverSwept = facts(NOW.minusHours(2), null, Map.of());
        assertThat(CaptureSituationRules.eventsNeedAttention(neverSwept, CLOCK, nsu(NsuProblem.NONE, true))).isFalse();
        assertThat(CaptureSituationRules.eventsNeedAttention(neverSwept, CLOCK, CaptureBasis.period(1440))).isTrue();
        assertThat(CaptureSituationRules.eventsNeedAttention(neverSwept, CLOCK, nsu(NsuProblem.STALE, true))).isTrue();
        assertThat(CaptureSituationRules.serviceInvoicesNeedAttention(neverSwept, null, CLOCK, nsu(NsuProblem.NONE, true))).isFalse();
        assertThat(CaptureSituationRules.serviceInvoicesNeedAttention(neverSwept, null, CLOCK, nsu(NsuProblem.FAILING, true))).isTrue();
    }

    @Test
    void periodFilterUsesTheQueueLimit() {
        SiegFacts facts = verified(NOW.minusHours(27));
        assertThat(CaptureSituationRules.sideNeedsAttention(facts, false, CLOCK, CaptureBasis.period(1875))).isFalse();
        assertThat(CaptureSituationRules.sideNeedsAttention(facts, false, CLOCK, CaptureBasis.period(1440))).isTrue();
    }
}
