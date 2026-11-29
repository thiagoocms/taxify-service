package br.com.cshub.taxify.domain.capture.nsu;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** N2-RN-27: the end of the first load at the pace of the last cycle (CT-N2-23). */
class NsuFirstLoadEstimateTest {

    private static final Instant NOW = Instant.parse("2026-11-29T02:18:00Z");

    @Test
    void ctN223AtThePaceOfTheLastCycle() {
        // 3,800 NSUs in 240,000 ms = 950 NSU/min; 323,003 left = 340 min (340.003, rounded to the minute)
        assertThat(NsuFirstLoadEstimate.estimatedEnd(NOW, 323_003L, 3_800, 240_000)).isEqualTo(NOW.plusSeconds(340 * 60));
    }

    @Test
    void roundsToTheNearestMinute() {
        // 1,000 NSUs per minute, 1,500 left = 1.5 min -> 2 min
        assertThat(NsuFirstLoadEstimate.estimatedEnd(NOW, 1_500L, 1_000, 60_000)).isEqualTo(NOW.plusSeconds(120));
        // now at :40 s goes to the next minute
        Instant at40 = NOW.plusSeconds(40);
        assertThat(NsuFirstLoadEstimate.estimatedEnd(at40, 1_000L, 1_000, 60_000)).isEqualTo(NOW.plusSeconds(120));
    }

    @Test
    void noMeasureNoEstimate() {
        assertThat(NsuFirstLoadEstimate.estimatedEnd(NOW, 100L, null, 1_000)).isNull();
        assertThat(NsuFirstLoadEstimate.estimatedEnd(NOW, 100L, 0, 1_000)).isNull();
        assertThat(NsuFirstLoadEstimate.estimatedEnd(NOW, 100L, 10, 0)).isNull();
        assertThat(NsuFirstLoadEstimate.estimatedEnd(NOW, 0L, 10, 1_000)).as("nothing left").isNull();
        assertThat(NsuFirstLoadEstimate.estimatedEnd(NOW, null, 10, 1_000)).isNull();
    }
}
