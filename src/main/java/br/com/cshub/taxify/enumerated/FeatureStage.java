package br.com.cshub.taxify.enumerated;

import java.util.Locale;
import java.util.Optional;

/**
 * The stage of a feature (ROM-RN-02), in the order the console sorts them. Any stage may go to any other, respecting
 * ROM-RN-04 (entering or leaving {@code GENERAL} is the platform owner's only).
 */
public enum FeatureStage {
    /** Only the platform admins (per user); in system context only the platform firm. */
    DEVELOPMENT,
    /** Every user of the platform firm ({@code PLATFORM_FIRM_ID}). */
    INTERNAL,
    /** The platform firm and the firms of the list. */
    PILOT,
    /** MVP: the same as {@code PILOT} (plan, profile and percentage come in phase 2). */
    BETA,
    /** Every firm. */
    GENERAL,
    /** Nobody. */
    DEPRECATED;

    /** The stage of a text (case and surrounding blanks ignored); empty when it is none. */
    public static Optional<FeatureStage> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(value.strip().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
