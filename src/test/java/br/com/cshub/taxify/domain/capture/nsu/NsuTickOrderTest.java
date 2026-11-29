package br.com.cshub.taxify.domain.capture.nsu;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** N2-RN-25 (CT-N2-21): the order of the firms in an NSU tick. */
class NsuTickOrderTest {

    private static final UUID F1 = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    private static final UUID F2 = UUID.fromString("00000000-0000-0000-0000-0000000000f2");
    private static final UUID F3 = UUID.fromString("00000000-0000-0000-0000-0000000000f3");
    private static final UUID F4 = UUID.fromString("00000000-0000-0000-0000-0000000000f4");

    private static NsuTickOrder.Candidate firm(UUID id, Long cursor, Long first, Long last) {
        return new NsuTickOrder.Candidate(id, "s-" + id, cursor, first, last);
    }

    @Test
    void theFirmUpToDateGoesFirstAndTheFirstLoadsFollowBySmallestLag() {
        // F1: lag 120 in an account of ~7.233 NSUs a day; F2 and F3 in the first load, 400.000 and 300.000 behind
        NsuTickOrder.Plan plan = NsuTickOrder.plan(List.of(
                firm(F2, 814_885L, 563_888L, 1_214_885L),
                firm(F1, 1_214_765L, 563_888L, 1_214_885L),
                firm(F3, 914_885L, 563_888L, 1_214_885L)), 50);

        assertThat(plan.upToDate()).extracting(NsuTickOrder.Candidate::firmId).containsExactly(F1);
        assertThat(plan.behind()).extracting(NsuTickOrder.Candidate::firmId).containsExactly(F3, F2);
    }

    @Test
    void oneDayOfTheAccountIsTheLimitAndATinyAccountUsesTheMinimum() {
        // density (900 - 0) / 90 = 10 a day: a lag of 10 is up to date, 11 is behind
        assertThat(NsuTickOrder.isUpToDate(firm(F1, 890L, 0L, 900L), 0)).isTrue();
        assertThat(NsuTickOrder.isUpToDate(firm(F1, 889L, 0L, 900L), 0)).isFalse();
        // with the minimum of one batch (50), a handful of NSUs behind is still up to date
        assertThat(NsuTickOrder.isUpToDate(firm(F1, 860L, 0L, 900L), 50)).isTrue();
    }

    @Test
    void aStreamThatNeverRanOrNeverPlacedItsCursorIsAFirstLoad() {
        NsuTickOrder.Plan plan = NsuTickOrder.plan(List.of(
                new NsuTickOrder.Candidate(F4, null, null, null, null),
                firm(F2, null, 1L, 1_000L),
                firm(F1, 1_000L, 1L, 1_000L)), 50);

        assertThat(plan.upToDate()).extracting(NsuTickOrder.Candidate::firmId).containsExactly(F1);
        assertThat(plan.behind()).extracting(NsuTickOrder.Candidate::firmId).as("the whole range, then the unknown")
                .containsExactly(F2, F4);
    }
}
