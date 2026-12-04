package br.com.cshub.taxify.enumerated;

/**
 * The state portal channel of a company and model (spec 2026-12-04-captura-saidas-por-uf, PES-RN-14), from the worst to
 * the best for the order of the coverage list: {@code NEVER_IMPORTED}, {@code STALE}, {@code COVERED},
 * {@code NO_RECENT_EMISSION}. {@code NOT_APPLICABLE} and {@code NOT_LINKED} come first in the evaluation (PES-RN-14 1, 1a).
 */
public enum StatePortalChannelStatus {
    NOT_APPLICABLE(0), NOT_LINKED(5), NEVER_IMPORTED(4), STALE(3), COVERED(2), NO_RECENT_EMISSION(1);

    private final int severity;

    StatePortalChannelStatus(int severity) {
        this.severity = severity;
    }

    /** Higher = worse; the company's status in the channel is the worst of its models (PES-RN-14). */
    public int severity() {
        return severity;
    }

    /** The order of the coverage list (6.2): NEVER_IMPORTED, STALE, COVERED, NO_RECENT_EMISSION, then the others. */
    public int listOrder() {
        return switch (this) {
            case NEVER_IMPORTED -> 0;
            case STALE -> 1;
            case COVERED -> 2;
            case NO_RECENT_EMISSION -> 3;
            case NOT_LINKED -> 4;
            case NOT_APPLICABLE -> 5;
        };
    }
}
