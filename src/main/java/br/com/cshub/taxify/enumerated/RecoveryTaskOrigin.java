package br.com.cshub.taxify.enumerated;

/**
 * Why a task of the period queue exists (NSU-RN-28), in the order the queue serves them: the gap the NSU skipped,
 * the first load of a company created with the NSU on, a manual period and the blocked-months recovery (the use of
 * before; null in the rows written before V90).
 */
public enum RecoveryTaskOrigin {
    NSU_GAP(1), NEW_COMPANY(2), MANUAL_PERIOD(3), BLOCKED_RECOVERY(4);

    private final int rank;

    RecoveryTaskOrigin(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    /** Created by the system - not counted in the firm's limit of open manual tasks. */
    public boolean system() {
        return this != MANUAL_PERIOD;
    }
}
