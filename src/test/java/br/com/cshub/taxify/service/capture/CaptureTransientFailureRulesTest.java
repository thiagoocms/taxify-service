package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureSituation;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.SiegFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.StageFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.TransientTolerance;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.Verdict;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A transient SIEG failure (429 / 5xx) is a warning while isolated and an error once it persists (2026-11-30, decisão
 * de produto, nenhuma regra fiscal). Hoje 2026-11-30 02:10 em Recife; tolerância padrão: 3 falhas seguidas, 24 h.
 */
class CaptureTransientFailureRulesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 30, 2, 10);
    private static final CaptureSituationRules.Clock CLOCK = new CaptureSituationRules.Clock(NOW, NOW.toLocalDate(), 24, 3);
    private static final TransientTolerance TOLERANCE = new TransientTolerance(3, 24);
    private static final LocalDateTime NEXT = NOW.plusMinutes(40);

    private static StageFacts stage(CaptureStage stage, CaptureFailureCode code, LocalDateTime failedAt, LocalDateTime lastSuccess,
                                    int inARow) {
        return new StageFacts(stage, true, failedAt, lastSuccess, failedAt, code, code == CaptureFailureCode.SIEG_RATE_LIMITED
                ? "429" : "504", null, null, inARow);
    }

    private static SiegFacts upToDate(StageFacts... stages) {
        Map<CaptureStage, StageFacts> map = new EnumMap<>(CaptureStage.class);
        for (StageFacts facts : stages) {
            map.put(facts.stage(), facts);
        }
        LocalDateTime checked = NOW.minusHours(1);
        LocalDate today = NOW.toLocalDate();
        return new SiegFacts(true, true, true, NOW.minusMinutes(30), 10, 10, checked, 5, 5, checked, today, today, today,
                null, null, null, null, null, null, map, 3);
    }

    @Test
    void anIsolated429IsAWarningWithTheNextAttempt() {
        StageFacts nfse = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_RATE_LIMITED, NOW.minusHours(2), NOW.minusHours(20), 1);

        Verdict verdict = CaptureSituationRules.sieg(upToDate(nfse), CLOCK, TOLERANCE, NEXT);

        assertThat(verdict.situation()).isEqualTo(CaptureSituation.ATRASADA);
        assertThat(verdict.reason().key()).isEqualTo("capture.reason.sieg.transient.SIEG_RATE_LIMITED");
        assertThat(verdict.reason().args()).containsExactly(NOW.minusHours(2), NEXT);
        assertThat(verdict.situation().severity()).isLessThan(CaptureSituation.COM_ERRO.severity());
    }

    /** Production 2026-11-30: a lap of ~30 h; the last success is the previous lap (30 h), older than the fixed 24 h. */
    @Test
    void theWindowFollowsTheRealLapOfTheQueue() {
        StageFacts nfse = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_RATE_LIMITED, NOW.minusHours(2), NOW.minusHours(32), 1);
        assertThat(CaptureSituationRules.sieg(upToDate(nfse), CLOCK, TOLERANCE, NEXT).situation()).isEqualTo(CaptureSituation.COM_ERRO);

        TransientTolerance byLap = TransientTolerance.forQueue(3, 24, 30 * 60);
        assertThat(byLap.maxHoursWithoutSuccess()).isEqualTo(90);
        assertThat(CaptureSituationRules.sieg(upToDate(nfse), CLOCK, byLap, NEXT).situation()).isEqualTo(CaptureSituation.ATRASADA);

        // two whole laps with only failures is still waiting; the third (or 4 days without success) is an error
        StageFacts second = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_UNAVAILABLE, NOW.minusHours(2), NOW.minusHours(62), 2);
        assertThat(CaptureSituationRules.sieg(upToDate(second), CLOCK, byLap, NEXT).situation()).isEqualTo(CaptureSituation.ATRASADA);
        StageFacts third = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_UNAVAILABLE, NOW.minusHours(2), NOW.minusHours(92), 3);
        assertThat(CaptureSituationRules.sieg(upToDate(third), CLOCK, byLap, NEXT).situation()).isEqualTo(CaptureSituation.COM_ERRO);
        StageFacts old = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_UNAVAILABLE, NOW.minusHours(2), NOW.minusHours(100), 1);
        assertThat(CaptureSituationRules.sieg(upToDate(old), CLOCK, byLap, NEXT).situation()).isEqualTo(CaptureSituation.COM_ERRO);
    }

    /** A non transient failure (credential refused) is an error whatever the lap. */
    @Test
    void aPersistentFailureIsStillAnErrorWhateverTheLap() {
        StageFacts auth = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_AUTH, NOW.minusHours(2), NOW.minusHours(5), 1);
        assertThat(CaptureSituationRules.sieg(upToDate(auth), CLOCK, TransientTolerance.forQueue(3, 24, 30 * 60), NEXT).situation())
                .isEqualTo(CaptureSituation.COM_ERRO);
    }

    @Test
    void aShortOrUnknownLapKeepsTheConfiguredHours() {
        assertThat(TransientTolerance.forQueue(3, 24, 0).maxHoursWithoutSuccess()).isEqualTo(24);
        assertThat(TransientTolerance.forQueue(3, 24, 120).maxHoursWithoutSuccess()).isEqualTo(24);
    }

    @Test
    void withoutTheQueueEstimateTheReasonHasNoTime() {
        StageFacts nfse = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_UNAVAILABLE, NOW.minusHours(1), NOW.minusHours(5), 2);

        Verdict verdict = CaptureSituationRules.sieg(upToDate(nfse), CLOCK, TOLERANCE, null);

        assertThat(verdict.situation()).isEqualTo(CaptureSituation.ATRASADA);
        assertThat(verdict.reason().key()).isEqualTo("capture.reason.sieg.transient.SIEG_UNAVAILABLE.notime");
    }

    /** The production case: last success 28/11 14:42, now 30/11 02:10 = 35 h 28 min without success. */
    @Test
    void moreThan24HoursWithoutSuccessIsAnError() {
        StageFacts nfse = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_RATE_LIMITED, LocalDateTime.of(2026, 11, 29, 19, 57),
                LocalDateTime.of(2026, 11, 28, 14, 42), 2);

        Verdict verdict = CaptureSituationRules.sieg(upToDate(nfse), CLOCK, TOLERANCE, NEXT);

        assertThat(verdict.situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(verdict.failureCode()).isEqualTo(CaptureFailureCode.SIEG_RATE_LIMITED);
    }

    @Test
    void exactly24HoursIsStillAWarningAndThreeInARowIsAnError() {
        StageFacts at24 = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_RATE_LIMITED, NOW.minusHours(1), NOW.minusHours(24), 2);
        assertThat(CaptureSituationRules.sieg(upToDate(at24), CLOCK, TOLERANCE, NEXT).situation()).isEqualTo(CaptureSituation.ATRASADA);

        StageFacts third = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_RATE_LIMITED, NOW.minusHours(1), NOW.minusHours(3), 3);
        assertThat(CaptureSituationRules.sieg(upToDate(third), CLOCK, TOLERANCE, NEXT).situation()).isEqualTo(CaptureSituation.COM_ERRO);
    }

    @Test
    void aStageThatNeverSucceededIsJudgedByTheCountOnly() {
        StageFacts first = stage(CaptureStage.SIEG_ISSUED, CaptureFailureCode.SIEG_RATE_LIMITED, NOW.minusHours(1), null, 1);
        assertThat(CaptureSituationRules.sieg(upToDate(first), CLOCK, TOLERANCE, NEXT).situation()).isEqualTo(CaptureSituation.ATRASADA);
    }

    @Test
    void aNonTransientFailureIsAlwaysAnErrorAndWinsOverAWarning() {
        StageFacts rateLimited = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_RATE_LIMITED, NOW.minusMinutes(10), NOW.minusHours(2), 1);
        StageFacts auth = new StageFacts(CaptureStage.SIEG_RECEIVED, true, NOW.minusHours(3), NOW.minusHours(5), NOW.minusHours(3),
                CaptureFailureCode.SIEG_AUTH, "401", null, null, 1);

        Verdict verdict = CaptureSituationRules.sieg(upToDate(rateLimited, auth), CLOCK, TOLERANCE, NEXT);

        assertThat(verdict.situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(verdict.failureCode()).isEqualTo(CaptureFailureCode.SIEG_AUTH);
    }

    @Test
    void withoutToleranceTheOldRuleStands() {
        StageFacts nfse = stage(CaptureStage.SIEG_NFSE, CaptureFailureCode.SIEG_RATE_LIMITED, NOW.minusHours(2), NOW.minusHours(20), 1);

        assertThat(CaptureSituationRules.sieg(upToDate(nfse), CLOCK).situation()).isEqualTo(CaptureSituation.COM_ERRO);
    }

    @Test
    void aResolvedFailureIsNotTolerated() {
        StageFacts resolved = new StageFacts(CaptureStage.SIEG_NFSE, false, NOW, NOW, NOW.minusHours(1),
                CaptureFailureCode.SIEG_RATE_LIMITED, "429", null, null, 0);
        assertThat(CaptureSituationRules.toleratedTransient(resolved, TOLERANCE, NOW)).isFalse();
        assertThat(CaptureSituationRules.sieg(upToDate(resolved), CLOCK, TOLERANCE, NEXT).situation()).isEqualTo(CaptureSituation.EM_DIA);
    }
}
