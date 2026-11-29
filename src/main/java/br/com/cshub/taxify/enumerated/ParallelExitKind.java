package br.com.cshub.taxify.enumerated;

/**
 * How the parallel of the SIEG NSU ended (N2-RN-02): {@code CRITERIA_MET} (the exit criterion was ready),
 * {@code OVERRIDE} (approved without it, with a reason of the closed list) or {@code DIRECT} (NSU turned on without a
 * parallel, {@code parallel=false}, or an old row migrated by V90_7).
 */
public enum ParallelExitKind {
    CRITERIA_MET,
    OVERRIDE,
    DIRECT
}
