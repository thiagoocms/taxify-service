package br.com.cshub.taxify.domain.capture.nsu;

import br.com.cshub.taxify.enumerated.NsuHealthLevel;
import br.com.cshub.taxify.enumerated.NsuHealthReason;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** N2-RN-37 with the numbers of the spec (CT-N2-30, 31, CA-N2-24). */
class NsuHealthTest {

    private static final Instant NOW = Instant.parse("2026-12-01T13:00:00Z");
    private static final NsuHealth.Thresholds LIMITS = new NsuHealth.Thresholds(30, 120, 6);

    /** A stream out of the first load, up to date one minute ago, nothing wrong. */
    private static NsuHealth.Facts healthy() {
        return facts(null, null, 0, true, NOW.minus(1, ChronoUnit.MINUTES));
    }

    private static NsuHealth.Facts facts(String failure, String warning, int failures, boolean firstLoadDone, Instant upToDate) {
        return new NsuHealth.Facts(failure, warning, failures, firstLoadDone, upToDate, false, 0, 0, 0, false, false);
    }

    private static NsuHealth.Result evaluate(NsuHealth.Facts facts) {
        return NsuHealth.evaluate(facts, LIMITS, NOW);
    }

    @Test
    void aStreamUpToDateWithNothingWrongIsOk() {
        NsuHealth.Result result = evaluate(healthy());
        assertThat(result.level()).isEqualTo(NsuHealthLevel.OK);
        assertThat(result.reasons()).isEmpty();
    }

    @Test
    void sixFailuresInARowAreCriticalAndTwoAreAttentionAndOneDoneCycleBringsItBack() {
        // CT-N2-30: 6 cycles of PROVIDER_UNAVAILABLE = 30 min
        assertThat(evaluate(facts("PROVIDER_UNAVAILABLE", null, 6, true, NOW.minus(1, ChronoUnit.MINUTES))).level())
                .isEqualTo(NsuHealthLevel.CRITICAL);
        assertThat(evaluate(facts("PROVIDER_UNAVAILABLE", null, 5, true, NOW.minus(1, ChronoUnit.MINUTES))).reasons())
                .containsExactly(NsuHealthReason.FAILING);
        assertThat(evaluate(facts("PROVIDER_UNAVAILABLE", null, 1, true, NOW.minus(1, ChronoUnit.MINUTES))).level())
                .isEqualTo(NsuHealthLevel.OK);
        assertThat(evaluate(facts(null, null, 0, true, NOW)).level()).isEqualTo(NsuHealthLevel.OK);
    }

    @Test
    void notUpToDateFor40MinutesIsAttentionAnd130IsCritical() {
        // CT-N2-31: only outside the first load
        assertThat(evaluate(facts(null, null, 0, true, NOW.minus(40, ChronoUnit.MINUTES))).reasons())
                .containsExactly(NsuHealthReason.STALE);
        assertThat(evaluate(facts(null, null, 0, true, NOW.minus(40, ChronoUnit.MINUTES))).level()).isEqualTo(NsuHealthLevel.ATTENTION);
        assertThat(evaluate(facts(null, null, 0, true, NOW.minus(130, ChronoUnit.MINUTES))).reasons())
                .containsExactly(NsuHealthReason.STALE_CRITICAL);
        assertThat(evaluate(facts(null, null, 0, true, NOW.minus(30, ChronoUnit.MINUTES))).level()).isEqualTo(NsuHealthLevel.OK);
        assertThat(evaluate(facts(null, null, 0, true, NOW.minus(120, ChronoUnit.MINUTES))).level()).isEqualTo(NsuHealthLevel.ATTENTION);
    }

    @Test
    void theFirstLoadIsInformativeAndNeverStale() {
        NsuHealth.Result result = evaluate(facts(null, null, 0, false, null));
        assertThat(result.level()).isEqualTo(NsuHealthLevel.FIRST_LOAD);
        assertThat(result.reasons()).containsExactly(NsuHealthReason.FIRST_LOAD);
        NsuHealth.Facts waiting = new NsuHealth.Facts(null, null, 0, false, null, false, 0, 0, 0, false, true);
        assertThat(evaluate(waiting).level()).isEqualTo(NsuHealthLevel.FIRST_LOAD_WAITING);
        // a problem during the first load still wins over the information
        assertThat(evaluate(facts("CREDENTIAL_MISSING", null, 1, false, null)).level()).isEqualTo(NsuHealthLevel.CRITICAL);
    }

    @Test
    void aMissingOrRefusedKeyIsCriticalWhateverTheFailureCount() {
        assertThat(evaluate(facts("CREDENTIAL_MISSING", null, 1, true, NOW)).reasons()).containsExactly(NsuHealthReason.CREDENTIAL_MISSING);
        assertThat(evaluate(facts("PROVIDER_AUTH_FAILED", null, 0, true, NOW)).level()).isEqualTo(NsuHealthLevel.CRITICAL);
    }

    @Test
    void theAttentionReasonsAndTheCriticalGap() {
        NsuHealth.Facts attention = new NsuHealth.Facts(null, "CREDENTIAL_CHANGED", 0, true, NOW, false, 1, 2, 3, true, false);
        NsuHealth.Result result = evaluate(attention);
        assertThat(result.level()).isEqualTo(NsuHealthLevel.ATTENTION);
        assertThat(result.reasons()).containsExactlyInAnyOrder(NsuHealthReason.READ_FAILURES_PENDING,
                NsuHealthReason.READ_FAILURES_STILL_FAILING, NsuHealthReason.SKIPPED_NSU, NsuHealthReason.PARALLEL_OVERDUE,
                NsuHealthReason.CREDENTIAL_CHANGED);
        NsuHealth.Facts gap = new NsuHealth.Facts(null, "NSU_GAP", 0, true, NOW, true, 0, 0, 0, false, false);
        assertThat(evaluate(gap).level()).isEqualTo(NsuHealthLevel.CRITICAL);
        assertThat(evaluate(gap).reasons()).containsExactly(NsuHealthReason.GAP_NOT_RECOVERED);
    }

    @Test
    void aChangedKeyKeepsTheStreamInAttentionFor24HoursAfterTheChangeEvenWithoutTheWarning() {
        NsuHealth.Facts justChanged = new NsuHealth.Facts(null, null, 0, true, NOW, false, 0, 0, 0, false, false,
                NOW.minus(23, ChronoUnit.HOURS));
        assertThat(evaluate(justChanged).reasons()).containsExactly(NsuHealthReason.CREDENTIAL_CHANGED);
        assertThat(evaluate(justChanged).level()).isEqualTo(NsuHealthLevel.ATTENTION);
        NsuHealth.Facts dayAfter = new NsuHealth.Facts(null, null, 0, true, NOW, false, 0, 0, 0, false, false,
                NOW.minus(24, ChronoUnit.HOURS));
        assertThat(evaluate(dayAfter).level()).isEqualTo(NsuHealthLevel.OK);
        // during the first load again, the change still shows next to it
        NsuHealth.Facts reloading = new NsuHealth.Facts(null, null, 0, false, null, false, 0, 0, 0, false, false,
                NOW.minus(1, ChronoUnit.HOURS));
        assertThat(evaluate(reloading).reasons()).containsExactly(NsuHealthReason.CREDENTIAL_CHANGED, NsuHealthReason.FIRST_LOAD);
        assertThat(evaluate(reloading).level()).isEqualTo(NsuHealthLevel.ATTENTION);
    }
}
