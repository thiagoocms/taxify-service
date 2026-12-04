package br.com.cshub.taxify.domain.stateportal;

import br.com.cshub.taxify.enumerated.StatePortalChannelStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collection;

/**
 * The state portal channel of a company (spec 2026-12-04, PES-RN-14). Pure: the facts come in, no I/O.
 */
public final class StatePortalChannelRules {

    /** PES-RN-14 2 and 3: "emits" = an outgoing note of the model, from any origin, in these many days. */
    public static final int RECENT_EMISSION_DAYS = 90;

    /**
     * The facts of one company and model.
     *
     * @param notLinked             the linked list was read in the last 48 h and the company is not in it (phase 1b)
     * @param coveredUntil          {@code state_portal_coverage.covered_until}; null = never imported
     * @param lastOutboundAnySource the last outgoing note of the model, from any origin (null = none in 90 days)
     */
    public record Facts(boolean notLinked, LocalDate coveredUntil, LocalDateTime lastOutboundAnySource) {
    }

    private StatePortalChannelRules() {
    }

    /** PES-RN-14 1a to 5, in this order (NOT_APPLICABLE is decided before, by the registry). */
    public static StatePortalChannelStatus status(Facts facts, LocalDate today, int reminderDays) {
        if (facts.notLinked()) {
            return StatePortalChannelStatus.NOT_LINKED;
        }
        boolean emits = facts.lastOutboundAnySource() != null
                && !facts.lastOutboundAnySource().toLocalDate().isBefore(today.minusDays(RECENT_EMISSION_DAYS));
        if (facts.coveredUntil() == null) {
            return emits ? StatePortalChannelStatus.NEVER_IMPORTED : StatePortalChannelStatus.NO_RECENT_EMISSION;
        }
        return daysWithoutImport(facts.coveredUntil(), today) > reminderDays ? StatePortalChannelStatus.STALE
                : StatePortalChannelStatus.COVERED;
    }

    /** CA-PES-10: today (Recife) − covered_until; 04/12 − 24/11 = 10. */
    public static long daysWithoutImport(LocalDate coveredUntil, LocalDate today) {
        return coveredUntil == null ? 0 : Math.max(0, ChronoUnit.DAYS.between(coveredUntil, today));
    }

    /** The company's status in the channel: the worst of its models. */
    public static StatePortalChannelStatus worst(Collection<StatePortalChannelStatus> statuses) {
        StatePortalChannelStatus worst = null;
        for (StatePortalChannelStatus status : statuses) {
            if (worst == null || status.severity() > worst.severity()) {
                worst = status;
            }
        }
        return worst == null ? StatePortalChannelStatus.NO_RECENT_EMISSION : worst;
    }
}
