package br.com.cshub.taxify.enumerated;

/** The changes only the platform owner makes (ROM-RN-04), in the {@code action} of the 403. */
public enum FeatureOwnerAction {
    /** Putting a feature in {@code GENERAL} or taking it out (any feature). */
    STAGE_GENERAL,
    /** Releasing the kill switch of a feature that requires the owner (anyone of the platform turns it on). */
    KILL_SWITCH
}
