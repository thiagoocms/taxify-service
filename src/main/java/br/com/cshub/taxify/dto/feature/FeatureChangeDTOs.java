package br.com.cshub.taxify.dto.feature;

import java.util.List;
import java.util.UUID;

/**
 * The bodies of the console's changes (section 6.2 of the spec): each carries the reason (10 to 500 characters,
 * ROM-RN-11) and the {@code version} the console read (ROM-RN-08: another version = 409).
 */
public final class FeatureChangeDTOs {

    private FeatureChangeDTOs() {
    }

    /** {@code PUT /platform/features/{key}/stage}. */
    public record StageChange(String stage, String reason, Long version) {
    }

    /** {@code PUT /platform/features/{key}/kill-switch}: {@code active = true} turns the feature off for everyone. */
    public record KillSwitchChange(Boolean active, String reason, Long version) {
    }

    /** {@code PUT /platform/features/{key}/firms}: the whole list (at most 500). */
    public record FirmsChange(List<UUID> firmIds, String reason, Long version) {
    }
}
