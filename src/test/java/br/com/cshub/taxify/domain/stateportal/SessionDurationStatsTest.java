package br.com.cshub.taxify.domain.stateportal;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The e-Fisco session telemetry (Tony, 2026-12-03): the duration interval and the kind of expiry. */
class SessionDurationStatsTest {

    @Test
    void theDurationIntervalHasMedianAndP90ByNearestRank() {
        List<SessionDurationStats.Sample> samples = new ArrayList<>();
        for (long i = 1; i <= 10; i++) {
            samples.add(new SessionDurationStats.Sample(i * 60, i * 60 + 30, 10L));
        }

        assertThat(SessionDurationStats.durationMin(samples)).isEqualTo(new SessionDurationStats.Percentiles(300L, 540L));
        assertThat(SessionDurationStats.durationMax(samples)).isEqualTo(new SessionDurationStats.Percentiles(330L, 570L));
        assertThat(SessionDurationStats.durationMin(List.of())).isEqualTo(new SessionDurationStats.Percentiles(null, null));
    }

    @Test
    void lessThanTenSessionsIsNotEnough() {
        List<SessionDurationStats.Sample> samples = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            samples.add(new SessionDurationStats.Sample(600L, 1200L, 1200L));
        }

        SessionDurationStats.Expiry expiry = SessionDurationStats.expiry(samples);

        assertThat(expiry.kind()).isEqualTo(SessionDurationStats.ExpiryKind.INSUFFICIENT_DATA);
        assertThat(expiry.estimateMinutes()).isNull();
        assertThat(expiry.sessions()).isEqualTo(9);
    }

    @Test
    void aStableIdleBeforeTheEndMeansIdleExpiry() {
        List<SessionDurationStats.Sample> samples = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            // sessions of very different lengths, always ending ~20 min after the last request
            samples.add(new SessionDurationStats.Sample(600L + i * 900L, 1800L + i * 900L, 1200L + (i % 3) * 10L));
        }

        SessionDurationStats.Expiry expiry = SessionDurationStats.expiry(samples);

        assertThat(expiry.kind()).isEqualTo(SessionDurationStats.ExpiryKind.IDLE);
        assertThat(expiry.estimateMinutes()).isEqualTo(20L);
        assertThat(expiry.idleSpread()).isLessThan(expiry.durationSpread());
    }

    @Test
    void aStableDurationMeansAbsoluteExpiry() {
        List<SessionDurationStats.Sample> samples = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            // always ~2 h from the start, whatever the idle time before the end
            samples.add(new SessionDurationStats.Sample(7000L, 7200L + (i % 2) * 30L, 60L + i * 300L));
        }

        SessionDurationStats.Expiry expiry = SessionDurationStats.expiry(samples);

        assertThat(expiry.kind()).isEqualTo(SessionDurationStats.ExpiryKind.ABSOLUTE);
        assertThat(expiry.estimateMinutes()).isEqualTo(120L);
        assertThat(expiry.sessions()).isEqualTo(12);
    }
}
