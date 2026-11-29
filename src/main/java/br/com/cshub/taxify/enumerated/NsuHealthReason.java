package br.com.cshub.taxify.enumerated;

/**
 * N2-RN-37: the codes that say why a stream's health is not {@code OK} - a closed list the screens translate. Each one
 * belongs to the level it raises.
 */
public enum NsuHealthReason {
    // CRITICAL
    CREDENTIAL_MISSING(NsuHealthLevel.CRITICAL),
    PROVIDER_AUTH_FAILED(NsuHealthLevel.CRITICAL),
    FAILING_CRITICAL(NsuHealthLevel.CRITICAL),
    STALE_CRITICAL(NsuHealthLevel.CRITICAL),
    GAP_NOT_RECOVERED(NsuHealthLevel.CRITICAL),
    // ATTENTION
    FAILING(NsuHealthLevel.ATTENTION),
    STALE(NsuHealthLevel.ATTENTION),
    READ_FAILURES_PENDING(NsuHealthLevel.ATTENTION),
    READ_FAILURES_STILL_FAILING(NsuHealthLevel.ATTENTION),
    SKIPPED_NSU(NsuHealthLevel.ATTENTION),
    PARALLEL_OVERDUE(NsuHealthLevel.ATTENTION),
    CREDENTIAL_CHANGED(NsuHealthLevel.ATTENTION),
    // informative
    FIRST_LOAD(NsuHealthLevel.FIRST_LOAD),
    FIRST_LOAD_WAITING(NsuHealthLevel.FIRST_LOAD_WAITING);

    private final NsuHealthLevel level;

    NsuHealthReason(NsuHealthLevel level) {
        this.level = level;
    }

    public NsuHealthLevel level() {
        return level;
    }
}
