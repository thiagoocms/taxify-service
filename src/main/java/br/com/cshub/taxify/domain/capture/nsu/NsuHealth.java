package br.com.cshub.taxify.domain.capture.nsu;

import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.NsuHealthLevel;
import br.com.cshub.taxify.enumerated.NsuHealthReason;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * N2-RN-37: the health of a firm's NSU stream, worked out on every read from the stream's own numbers (no routine, no
 * I/O). The worst level that applies wins; {@code reasons} lists every code that applied. Counts and codes only.
 */
public final class NsuHealth {

    /** The limits ({@code TAXIFY_SIEG_NSU_HEALTH_*}). */
    public record Thresholds(int attentionStaleMinutes, int criticalStaleMinutes, int criticalFailures) {
    }

    /**
     * What the stream says today.
     *
     * @param failureCode        {@code capture_stream.failure_code} (null = none)
     * @param warningCode        {@code capture_stream.warning_code}
     * @param firstLoadDone      {@code first_load_done_at} is set (the first load is over)
     * @param upToDateReference  {@code last_up_to_date_at}, else {@code first_load_done_at}: when the stream was last at the end
     * @param gapNotRecovered    an {@code NSU_GAP} recovery task open for more than 24 h, or an NSU not delivered
     *                           whose reconsulta expired in the last 24 h (NSU-RN-10)
     * @param pendingOver48h     read failures {@code PENDING} for more than 48 h
     * @param stillFailing       read failures {@code STILL_FAILING}
     * @param skippedNsuToday    {@code skipped_nsu} of today
     * @param overdue            the parallel is past its target date without approval
     * @param waitingTurn        the first load waits its turn (N2-RN-25)
     * @param credentialChangedAt when the stream last started over for a changed key ({@code credential_changed_at})
     */
    public record Facts(String failureCode, String warningCode, int consecutiveFailures, boolean firstLoadDone,
                        Instant upToDateReference, boolean gapNotRecovered, int pendingOver48h, int stillFailing,
                        int skippedNsuToday, boolean overdue, boolean waitingTurn, Instant credentialChangedAt) {

        public Facts(String failureCode, String warningCode, int consecutiveFailures, boolean firstLoadDone,
                     Instant upToDateReference, boolean gapNotRecovered, int pendingOver48h, int stillFailing,
                     int skippedNsuToday, boolean overdue, boolean waitingTurn) {
            this(failureCode, warningCode, consecutiveFailures, firstLoadDone, upToDateReference, gapNotRecovered,
                    pendingOver48h, stillFailing, skippedNsuToday, overdue, waitingTurn, null);
        }
    }

    /** N2-RN-37: a changed key keeps the stream in ATTENTION this long after it was seen. */
    static final Duration CREDENTIAL_CHANGED_WINDOW = Duration.ofHours(24);

    public record Result(NsuHealthLevel level, List<NsuHealthReason> reasons) {
        public Result {
            reasons = List.copyOf(reasons);
        }
    }

    private NsuHealth() {
    }

    public static Result evaluate(Facts facts, Thresholds limits, Instant now) {
        List<NsuHealthReason> reasons = new ArrayList<>();
        if (CaptureStreamCode.CREDENTIAL_MISSING.name().equals(facts.failureCode())) {
            reasons.add(NsuHealthReason.CREDENTIAL_MISSING);
        }
        if (CaptureStreamCode.PROVIDER_AUTH_FAILED.name().equals(facts.failureCode())) {
            reasons.add(NsuHealthReason.PROVIDER_AUTH_FAILED);
        }
        if (facts.consecutiveFailures() >= Math.max(1, limits.criticalFailures())) {
            reasons.add(NsuHealthReason.FAILING_CRITICAL);
        } else if (facts.consecutiveFailures() >= 2) {
            reasons.add(NsuHealthReason.FAILING);
        }
        if (facts.firstLoadDone()) {
            Duration behind = facts.upToDateReference() == null ? null : Duration.between(facts.upToDateReference(), now);
            if (behind != null && behind.toMinutes() > limits.criticalStaleMinutes()) {
                reasons.add(NsuHealthReason.STALE_CRITICAL);
            } else if (behind != null && behind.toMinutes() > limits.attentionStaleMinutes()) {
                reasons.add(NsuHealthReason.STALE);
            }
        }
        if (facts.gapNotRecovered()) {
            reasons.add(NsuHealthReason.GAP_NOT_RECOVERED);
        }
        if (facts.pendingOver48h() > 0) {
            reasons.add(NsuHealthReason.READ_FAILURES_PENDING);
        }
        if (facts.stillFailing() > 0) {
            reasons.add(NsuHealthReason.READ_FAILURES_STILL_FAILING);
        }
        if (facts.skippedNsuToday() > 0) {
            reasons.add(NsuHealthReason.SKIPPED_NSU);
        }
        if (facts.overdue()) {
            reasons.add(NsuHealthReason.PARALLEL_OVERDUE);
        }
        boolean changedRecently = facts.credentialChangedAt() != null
                && Duration.between(facts.credentialChangedAt(), now).compareTo(CREDENTIAL_CHANGED_WINDOW) < 0;
        if (changedRecently || CaptureStreamCode.CREDENTIAL_CHANGED.name().equals(facts.warningCode())) {
            reasons.add(NsuHealthReason.CREDENTIAL_CHANGED);
        }
        if (!facts.firstLoadDone()) {
            reasons.add(facts.waitingTurn() ? NsuHealthReason.FIRST_LOAD_WAITING : NsuHealthReason.FIRST_LOAD);
        }
        NsuHealthLevel level = reasons.stream().map(NsuHealthReason::level).min(Enum::compareTo).orElse(NsuHealthLevel.OK);
        return new Result(level, reasons);
    }
}
