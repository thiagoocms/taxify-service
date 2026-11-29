package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.enumerated.CaptureChannel;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureSituation;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.DirectFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.StageFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.Verdict;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** CTD-RN-02 and 21: the CT-e channel of the SEFAZ in the capture panel - the direct rules, the switch, the company. */
class CaptureCteChannelRulesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 29, 10, 0);
    private static final CaptureSituationRules.Clock CLOCK = new CaptureSituationRules.Clock(NOW, NOW.toLocalDate(), 24, 3);

    private static DirectFacts cte(boolean firmAllowed, boolean plan, boolean ufCovered, boolean certificate, LocalDateTime lastRunAt,
                                   String lastStatus, StageFacts stage) {
        return new DirectFacts(CaptureChannel.SEFAZ_CTE, firmAllowed, plan, true, false, ufCovered, false, certificate,
                LocalDate.of(2027, 12, 31), lastRunAt != null, lastRunAt, lastStatus, stage);
    }

    @Test
    void theSwitchOffIsOutOfPlanWithItsOwnReasonButTheBlockComesFirst() {
        Verdict off = CaptureSituationRules.cte(cte(true, true, true, true, null, null, null), false, CLOCK);
        assertThat(off.situation()).isEqualTo(CaptureSituation.FORA_DO_PLANO);
        assertThat(off.reason().key()).isEqualTo("capture.reason.cte.disabled");

        Verdict blocked = CaptureSituationRules.cte(cte(false, true, true, true, null, null, null), false, CLOCK);
        assertThat(blocked.situation()).isEqualTo(CaptureSituation.BLOQUEADA);
    }

    @Test
    void theSameSituationsAsTheOtherDirectChannels() {
        assertThat(CaptureSituationRules.cte(cte(true, true, true, false, null, null, null), true, CLOCK).situation())
                .isEqualTo(CaptureSituation.NOT_CONFIGURED);
        assertThat(CaptureSituationRules.cte(cte(true, true, false, true, null, null, null), true, CLOCK).reason().key())
                .isEqualTo("capture.reason.sefaz.uf.not.covered");
        assertThat(CaptureSituationRules.cte(cte(true, false, true, true, null, null, null), true, CLOCK).reason().key())
                .isEqualTo("capture.reason.sefaz_cte.not.in.plan");
        assertThat(CaptureSituationRules.cte(cte(true, true, true, true, null, null, null), true, CLOCK).situation())
                .isEqualTo(CaptureSituation.NUNCA_TENTADA);
        assertThat(CaptureSituationRules.cte(cte(true, true, true, true, NOW.minusHours(4), "OK", null), true, CLOCK).situation())
                .isEqualTo(CaptureSituation.ATRASADA);
        assertThat(CaptureSituationRules.cte(cte(true, true, true, true, NOW.minusMinutes(20), "OK", null), true, CLOCK).situation())
                .isEqualTo(CaptureSituation.EM_DIA);
        StageFacts rejected = new StageFacts(CaptureStage.SEFAZ_CTE_DIST, true, NOW, null, NOW, CaptureFailureCode.SEFAZ_REJECTED,
                "215", null, null, 1);
        Verdict error = CaptureSituationRules.cte(cte(true, true, true, true, NOW.minusMinutes(20), "ERRO", rejected), true, CLOCK);
        assertThat(error.situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(error.failureCode()).isEqualTo(CaptureFailureCode.SEFAZ_REJECTED);
    }

    @Test
    void theCteCountsInTheCompanySituation() {
        // P-CTD-03: a real failure shows; not configured or off weighs nothing
        Verdict ok = Verdict.of(CaptureSituation.EM_DIA, null);
        Verdict error = new Verdict(CaptureSituation.COM_ERRO, null, CaptureFailureCode.SEFAZ_CONNECTION);
        Verdict off = Verdict.of(CaptureSituation.FORA_DO_PLANO, null);
        assertThat(CaptureSituationRules.company(true, ok, ok, ok, error).situation()).isEqualTo(CaptureSituation.COM_ERRO);
        assertThat(CaptureSituationRules.company(true, ok, ok, ok, off).situation()).isEqualTo(CaptureSituation.EM_DIA);
        assertThat(CaptureSituationRules.company(true, ok, ok, ok, Verdict.of(CaptureSituation.NOT_CONFIGURED, null)).situation())
                .isEqualTo(CaptureSituation.EM_DIA);
    }
}
