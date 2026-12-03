package br.com.cshub.taxify.enumerated;

/** What "Sincronizar agora" did with one source (spec 2026-12-03, section 6). */
public enum SyncNowSourceStatus {
    /** SIEG queued or resolved by the NSU; the others reserved and started in the background. */
    STARTED,
    /** SIEG: an open request already existed; the others: another run holds the company. */
    ALREADY_RUNNING,
    /** SIEG: cooldown; the others: the provider's mandatory wait (SNA-RN-03) - {@code retryAt}. */
    WAITING,
    /** SNA-RN-02, 05 - {@code notApplicableReason}. */
    NOT_APPLICABLE,
    /** SIEG: the firm's limits; the others: no background slot on this instance - {@code code}. */
    REFUSED
}
