package br.com.cshub.taxify.enumerated;

/**
 * N2-RN-37: the health of a firm's NSU stream, worst first (the console's default order). {@code FIRST_LOAD} is
 * informative (the first load is under way), {@code FIRST_LOAD_WAITING} says the stream waits its turn (N2-RN-25).
 */
public enum NsuHealthLevel {
    CRITICAL, ATTENTION, FIRST_LOAD_WAITING, FIRST_LOAD, OK;

    /** Needs a person's look (the alert e-mail and the aggregate count only these). */
    public boolean isProblem() {
        return this == CRITICAL || this == ATTENTION;
    }
}
