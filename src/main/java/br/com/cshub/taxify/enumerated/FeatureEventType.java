package br.com.cshub.taxify.enumerated;

/** The trail of the feature catalog (ROM-RN-11), in feature_flag_events. */
public enum FeatureEventType {
    /** The row written by the migration (author {@code system}). */
    SEEDED,
    STAGE_CHANGED,
    KILL_SWITCH_ON,
    KILL_SWITCH_OFF,
    FIRMS_CHANGED
}
