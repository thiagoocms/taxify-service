package br.com.cshub.taxify.enumerated;

/**
 * N2-RN-33: {@code PENDING} -&gt; {@code RESOLVED} | {@code STILL_FAILING} | {@code IGNORED_TYPE} | {@code EXPIRED}.
 * {@code STILL_FAILING} asks for the developer's analysis (it is still open for the exit criterion).
 */
public enum ReadFailureStatus {
    PENDING, RESOLVED, STILL_FAILING, IGNORED_TYPE, EXPIRED;

    /** Still counts as a problem (pending or failing again). */
    public boolean open() {
        return this == PENDING || this == STILL_FAILING;
    }
}
