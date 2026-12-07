package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.enumerated.CaptureChannel;
import br.com.cshub.taxify.enumerated.CaptureSituation;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regressao do fuso: no container a JVM roda em UTC, SefazDistService/NfseAdnService gravam {@code last_run_at} em UTC e o
 * painel compara com o relogio de Recife (-03). A janela de 3 h tem de valer sobre o mesmo instante, em qualquer fuso da
 * maquina (o teste passa o fuso da JVM, nao depende do da maquina).
 */
class CapturePanelJvmZoneTest {

    private static final ZoneId UTC = ZoneId.of("UTC");
    /** 10:00 em Recife = 13:00 UTC. */
    private static final LocalDateTime NOW_RECIFE = LocalDateTime.of(2026, 11, 27, 10, 0);
    private static final CaptureSituationRules.Clock CLOCK =
            new CaptureSituationRules.Clock(NOW_RECIFE, NOW_RECIFE.toLocalDate(), 24, 3);

    private static CaptureSituation sefazAt(LocalDateTime lastRunInJvmZone, ZoneId jvmZone) {
        LocalDateTime lastRun = CapturePanelQueryService.jvmToRecife(lastRunInJvmZone, jvmZone);
        CaptureSituationRules.DirectFacts facts = new CaptureSituationRules.DirectFacts(CaptureChannel.SEFAZ, true, true, true,
                false, true, false, true, LocalDate.of(2027, 3, 15), true, lastRun, "OK", null);
        return CaptureSituationRules.direct(facts, CLOCK).situation();
    }

    @Test
    void utcJvmExactlyThreeHoursIsStillUpToDateAndOneMinuteMoreIsLate() {
        // 07:00 Recife written by a UTC JVM is 10:00 UTC
        assertThat(sefazAt(LocalDateTime.of(2026, 11, 27, 10, 0), UTC)).isEqualTo(CaptureSituation.EM_DIA);
        assertThat(sefazAt(LocalDateTime.of(2026, 11, 27, 9, 59), UTC)).isEqualTo(CaptureSituation.ATRASADA);
    }

    @Test
    void theSameBoundaryHoldsWhenTheJvmIsInRecife() {
        ZoneId recife = ZoneId.of("America/Recife");
        assertThat(sefazAt(LocalDateTime.of(2026, 11, 27, 7, 0), recife)).isEqualTo(CaptureSituation.EM_DIA);
        assertThat(sefazAt(LocalDateTime.of(2026, 11, 27, 6, 59), recife)).isEqualTo(CaptureSituation.ATRASADA);
    }

    @Test
    void aUtcTimeIsNotReadAsRecifeWallClock() {
        // 13:00 UTC is 10:00 in Recife: a run "just now" must not look 3 h old (nor 3 h in the future)
        assertThat(CapturePanelQueryService.jvmToRecife(LocalDateTime.of(2026, 11, 27, 13, 0), UTC)).isEqualTo(NOW_RECIFE);
        assertThat(sefazAt(LocalDateTime.of(2026, 11, 27, 13, 0), UTC)).isEqualTo(CaptureSituation.EM_DIA);
    }
}
