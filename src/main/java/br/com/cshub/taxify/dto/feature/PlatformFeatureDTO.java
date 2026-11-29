package br.com.cshub.taxify.dto.feature;

import br.com.cshub.taxify.enumerated.FeatureEffectiveSummary;
import br.com.cshub.taxify.enumerated.FeatureStage;

import java.time.OffsetDateTime;

/**
 * One feature in the platform console (section 6.2 of the spec). {@code ceiling} is {@code null} for a feature without
 * an environment variable; {@code inCode = false} = a row the code no longer declares (always off). {@code stage} is
 * {@code null} only for a text in the database the code doesn't know.
 */
public record PlatformFeatureDTO(String key, String application, String name, String description, String specRef,
                                 FeatureStage stage, boolean killSwitch, boolean requiresOwner, Ceiling ceiling,
                                 boolean failValue, boolean inCode, int firmCount, FeatureEffectiveSummary effectiveSummary,
                                 long version, OffsetDateTime updatedAt, String updatedBy) {

    /** The environment variable that still caps the feature (ROM-RN-05) and its value on this instance. */
    public record Ceiling(String variable, boolean enabled) {
    }
}
