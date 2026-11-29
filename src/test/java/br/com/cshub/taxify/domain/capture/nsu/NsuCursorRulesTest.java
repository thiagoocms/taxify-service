package br.com.cshub.taxify.domain.capture.nsu;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** NSU-RN-07a, 09, 10, 13, 22, 23, 24 and 25 with the numbers of the spec (CT-NSU-06, 12, 13, 16, 17, 19, 21). */
class NsuCursorRulesTest {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    private static final NsuRange REAL = new NsuRange(563_888, 1_214_885);

    // ------------------------------------------------------------------ NSU-RN-13 / 23: the reach

    @Test
    void theReachIsTheCurrentAndThePreviousMonthAndWalksAtTheTurnOfTheMonth() {
        NsuReach november = NsuReach.of(LocalDate.of(2026, 11, 27), 1, RECIFE);
        assertThat(november.limitDay()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(november.months(YearMonth.of(2026, 11))).containsExactly(YearMonth.of(2026, 10), YearMonth.of(2026, 11));

        // CA-NSU-23 / CT-NSU-21: on 01/12 the limit is November, nothing configured
        NsuReach december = NsuReach.of(LocalDate.of(2026, 12, 1), 1, RECIFE);
        assertThat(december.limitDay()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(december.isTooOld(OffsetDateTime.parse("2026-10-31T23:50:00-03:00").toInstant())).isTrue();
    }

    @Test
    void theAgeIsComparedInRecife() {
        NsuReach reach = NsuReach.of(LocalDate.of(2026, 11, 27), 1, RECIFE);
        // CT-NSU-19: 30/09 23:59 (-03:00) is September; 01/10 00:00 is October
        assertThat(reach.isTooOld(OffsetDateTime.parse("2026-09-30T23:59:00-03:00").toInstant())).isTrue();
        assertThat(reach.isTooOld(OffsetDateTime.parse("2026-10-01T00:00:00-03:00").toInstant())).isFalse();
        // the same instant written in UTC: 02:00Z on 01/10 is still 30/09 23:00 in Recife
        assertThat(reach.isTooOld(Instant.parse("2026-10-01T02:00:00Z"))).isTrue();
        assertThat(reach.isTooOld(null)).isFalse();
    }

    // ------------------------------------------------------------------ NSU-RN-22: the start point

    @Test
    void theSearchFindsThePointOfTheRealRangeInAboutTwentyProbesAndTheCursorStartsOneMarginBefore() {
        // CT-NSU-13: the first NSU issued on or after 01/10/2026 00:00 (Recife) is 787,000
        Instant limit = NsuReach.of(LocalDate.of(2026, 11, 27), 1, RECIFE).limitInstant();
        AtomicInteger calls = new AtomicInteger();
        NsuStartSearch.Result result = NsuStartSearch.search(REAL, limit, 10, nsu -> {
            calls.incrementAndGet();
            return Optional.of(nsu >= 787_000 ? limit.plusSeconds((nsu - 787_000) * 12) : limit.minusSeconds((787_000 - nsu) * 12 + 1));
        });

        assertThat(result.point()).isEqualTo(787_000);
        assertThat(result.probes()).isEqualTo(calls.get()).isLessThanOrEqualTo(21);
        assertThat(REAL.density()).isEqualTo(7_233);
        long margin = REAL.margin(1, 2_000);
        assertThat(margin).isEqualTo(7_233);
        long cursor = NsuStartSearch.startCursor(REAL, result.point(), margin);
        assertThat(cursor).isEqualTo(779_766);
        assertThat(NsuAdvance.nextBatch(cursor, REAL.last(), 50)).containsExactly(779_767, 779_816);
        assertThat(REAL.lag(cursor)).isEqualTo(435_119);
    }

    @Test
    void anNsuWithoutADateIsDecidedByTheNextNeighbour() {
        // CT-NSU-17: the middle NSUs are CF-e (no usable date); the first neighbour with a date decides
        Instant limit = Instant.parse("2026-10-01T03:00:00Z");
        Set<Long> undated = new HashSet<>(List.of(175L, 176L, 177L));
        NsuStartSearch.Result result = NsuStartSearch.search(new NsuRange(100, 250), limit, 10,
                nsu -> undated.contains(nsu) ? Optional.empty() : Optional.of(nsu >= 200 ? limit : limit.minusSeconds(60)));
        assertThat(result.point()).isEqualTo(200);
    }

    @Test
    void withNoDatedNeighbourTheSearchFails() {
        assertThatThrownBy(() -> NsuStartSearch.search(new NsuRange(1, 1_000), Instant.EPOCH, 3, nsu -> Optional.empty()))
                .isInstanceOf(NsuStartSearch.SearchFailed.class)
                .satisfies(e -> assertThat(((NsuStartSearch.SearchFailed) e).probes()).isEqualTo(3));
    }

    @Test
    void whenEverythingIsOlderThePointIsAfterTheLastNsu() {
        NsuStartSearch.Result result = NsuStartSearch.search(new NsuRange(10, 20), Instant.parse("2026-10-01T03:00:00Z"), 5,
                nsu -> Optional.of(Instant.parse("2026-09-01T03:00:00Z")));
        assertThat(result.point()).isEqualTo(21);
        assertThat(NsuStartSearch.startCursor(new NsuRange(10, 20), result.point(), 0)).isEqualTo(20);
    }

    @Test
    void aGapRepositionsOneMarginBeforeThePointAndNeverBelowTheFirst() {
        // CT-NSU-06: cursor 100, range 250..400, point 300, margin 20 -> cursor 279 (next batch from 280)
        NsuRange range = new NsuRange(250, 400);
        assertThat(range.expiredAfter(100)).isTrue();
        assertThat(range.expiredAfter(249)).isFalse();
        assertThat(NsuStartSearch.startCursor(range, 300, 20)).isEqualTo(279);
        assertThat(NsuStartSearch.startCursor(range, 255, 20)).isEqualTo(249);
    }

    @Test
    void theNearbyDisorderStaysInsideTheMargin() {
        // CA-NSU-22: a note issued on 01/10 that arrived just before the point found is inside the margin
        long point = 787_000;
        long cursor = NsuStartSearch.startCursor(REAL, point, REAL.margin(1, 2_000));
        assertThat(786_500L).isGreaterThan(cursor);
    }

    @Test
    void theCursorBehindIsOnlyCheckedWhenTheLagIsBiggerThanTheDaysSinceTheLimit() {
        // CA-NSU-24: a stream up to date (or a little behind) never runs the search
        assertThat(REAL.behind(REAL.last(), 57, 1)).isFalse();
        assertThat(REAL.behind(REAL.last() - 7_233L * 10, 57, 1)).isFalse();
        assertThat(REAL.behind(REAL.first(), 57, 1)).isTrue();
    }

    // ------------------------------------------------------------------ NSU-RN-07a / 10: the advance

    @Test
    void aCompleteBatchMovesTheCursorToItsLastNsu() {
        Set<Long> all = new HashSet<>();
        LongStream.rangeClosed(101, 130).forEach(all::add);
        NsuAdvance advance = NsuAdvance.after(101, 130, all, null, 0, 5);
        assertThat(advance.cursor()).isEqualTo(130);
        assertThat(advance.skipped()).isEmpty();
    }

    @Test
    void anIncompleteBatchSkipsTheMissingNsusAtOnceAndGoesToItsEnd() {
        // CT-NSU-12: 1,000,001..1,000,050 without 1,000,020 and 1,000,035
        Set<Long> delivered = new HashSet<>();
        LongStream.rangeClosed(1_000_001, 1_000_050).filter(n -> n != 1_000_020 && n != 1_000_035).forEach(delivered::add);
        NsuAdvance advance = NsuAdvance.after(1_000_001, 1_000_050, delivered, null, 0, 5);
        assertThat(advance.cursor()).isEqualTo(1_000_050);
        assertThat(advance.skipped()).containsExactly(1_000_020L, 1_000_035L);
        assertThat(advance.missingCursor()).isNull();
    }

    @Test
    void aMissingNsuLeftByTheOldRuleNeverHoldsTheNextBatch() {
        // the stream stopped at 120 under the old rule (3 ticks): with the batch delivering anything it goes on
        Set<Long> delivered = new HashSet<>();
        LongStream.rangeClosed(121, 150).forEach(delivered::add);
        NsuAdvance advance = NsuAdvance.after(120, 150, delivered, 120L, 3, 5);
        assertThat(advance.cursor()).isEqualTo(150);
        assertThat(advance.skipped()).containsExactly(120L);
        assertThat(advance.missingCursor()).isNull();
        assertThat(advance.missingAttempts()).isZero();
    }

    @Test
    void aWhollyEmptyBatchIsHeldForMaxRetriesTicksThenSkippedWhole() {
        // nothing delivered looks like the provider not answering: the cursor stays, then the batch goes after 5 ticks
        NsuAdvance tick = NsuAdvance.after(120, 122, Set.of(), null, 0, 5);
        assertThat(tick.cursor()).isEqualTo(119);
        assertThat(tick.skipped()).isEmpty();
        assertThat(tick.missingCursor()).isEqualTo(120);
        assertThat(tick.missingAttempts()).isEqualTo(1);
        for (int attempt = 2; attempt <= 4; attempt++) {
            tick = NsuAdvance.after(120, 122, Set.of(), tick.missingCursor(), tick.missingAttempts(), 5);
            assertThat(tick.cursor()).isEqualTo(119);
            assertThat(tick.missingAttempts()).isEqualTo(attempt);
        }
        NsuAdvance fifth = NsuAdvance.after(120, 122, Set.of(), tick.missingCursor(), tick.missingAttempts(), 5);
        assertThat(fifth.cursor()).isEqualTo(122);
        assertThat(fifth.skipped()).containsExactly(120L, 121L, 122L);
        assertThat(fifth.missingCursor()).isNull();
        assertThatThrownBy(() -> NsuAdvance.after(5, 4, Set.of(), null, 0, 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theReconsultaOfAnNsuNotDeliveredWaitsLongerEachTimeAndEndsAfterMaxRetries() {
        // NSU-RN-10: first after 5 min, then 10, 20, 40 min; with max-retries 5 the 5th empty answer expires the row
        Instant now = Instant.parse("2026-11-29T13:00:00Z");
        assertThat(NotDeliveredRetry.firstAt(now)).isEqualTo(now.plusSeconds(300));
        assertThat(NotDeliveredRetry.next(1, 5, now)).contains(now.plusSeconds(600));
        assertThat(NotDeliveredRetry.next(2, 5, now)).contains(now.plusSeconds(1_200));
        assertThat(NotDeliveredRetry.next(4, 5, now)).contains(now.plusSeconds(4_800));
        assertThat(NotDeliveredRetry.next(5, 5, now)).isEmpty();
        assertThat(NotDeliveredRetry.next(1, 0, now)).isEmpty(); // at least one attempt
        assertThat(NotDeliveredRetry.next(15, 30, now)).contains(now.plus(NotDeliveredRetry.MAX_DELAY));
    }

    @Test
    void theNextBatchIsAtMostFiftyAndNullWhenUpToDate() {
        // CA-NSU-01: cursor 100, last 130 -> 101..130
        assertThat(NsuAdvance.nextBatch(100, 130, 50)).containsExactly(101, 130);
        assertThat(NsuAdvance.nextBatch(130, 130, 50)).isNull();
        assertThat(NsuAdvance.nextBatch(0, 1_000, 50)).containsExactly(1, 50);
    }
}
