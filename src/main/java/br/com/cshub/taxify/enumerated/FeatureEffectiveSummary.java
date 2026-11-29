package br.com.cshub.taxify.enumerated;

/**
 * What a feature means right now, for the console's badge (ROM-RN-05). Decided in this order: the module, the ceiling,
 * the kill switch, the stage.
 */
public enum FeatureEffectiveSummary {
    /** {@code TAXIFY_FEATURE_FLAGS_ENABLED=false}: the console's stage does not apply, only the ceiling decides. */
    OFF_BY_MODULE,
    /** The environment variable (ceiling) is {@code false}: off for everyone, whatever the stage. */
    OFF_BY_CEILING,
    OFF_BY_KILL_SWITCH,
    /** {@code DEPRECATED}, or a row the code no longer declares (always off). */
    OFF_DEPRECATED,
    /** {@code DEVELOPMENT} or {@code INTERNAL}. */
    PLATFORM_ONLY,
    /** {@code PILOT} or {@code BETA}: the platform firm and the firms of the list. */
    PILOT,
    /** {@code GENERAL}. */
    ALL
}
