package br.com.cshub.taxify.enumerated;

/**
 * The situation of an obligation of a company in a competence (FM-RN-07). {@link #DONE} and {@link #NOT_APPLICABLE} are
 * what the user marked (the only ones stored); the others are calculated at each reading.
 */
public enum ObligationStatus {
    OVERDUE,
    DUE_SOON,
    PENDING,
    DONE,
    NOT_APPLICABLE,
    NO_DEADLINE,
    /** Fronteira only: the e-Fisco extract says it is paid; a suggestion, never stored. */
    PAID_AT_SOURCE;

    /** What the user may store: {@code PENDING} means "remove the marking". */
    public boolean isMarking() {
        return this == DONE || this == NOT_APPLICABLE;
    }
}
