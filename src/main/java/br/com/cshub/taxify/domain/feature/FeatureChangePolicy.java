package br.com.cshub.taxify.domain.feature;

import br.com.cshub.taxify.enumerated.FeatureOwnerAction;
import br.com.cshub.taxify.enumerated.FeatureStage;

import java.util.Optional;

/**
 * Who changes what in the console (ROM-RN-04 with Tony's decisions of 2026-11-29, P-ROM-02 b and P-ROM-03 a): pure, no
 * I/O. Any platform admin changes the stage among {@code DEVELOPMENT}, {@code INTERNAL}, {@code PILOT}, {@code BETA} and
 * {@code DEPRECATED}, edits the firm list in any stage and turns on any kill switch. Only the platform owner:
 * <ul>
 *   <li>puts any feature in {@code GENERAL} or takes it out of {@code GENERAL} ({@link FeatureOwnerAction#STAGE_GENERAL});</li>
 *   <li>releases the kill switch of a feature that requires the owner ({@link FeatureOwnerAction#KILL_SWITCH}) - turning
 *       it on is the safe direction, and an incident doesn't wait.</li>
 * </ul>
 */
public final class FeatureChangePolicy {

    private FeatureChangePolicy() {
    }

    /** The owner's action a stage change needs; empty when any platform admin may (or nothing changes). */
    public static Optional<FeatureOwnerAction> ownerActionForStage(FeatureStage from, FeatureStage to) {
        if (from == to) {
            return Optional.empty();
        }
        return from == FeatureStage.GENERAL || to == FeatureStage.GENERAL
                ? Optional.of(FeatureOwnerAction.STAGE_GENERAL) : Optional.empty();
    }

    /** The owner's action a kill switch change needs; empty when any platform admin may (or nothing changes). */
    public static Optional<FeatureOwnerAction> ownerActionForKillSwitch(boolean requiresOwner, boolean active, boolean wanted) {
        return requiresOwner && active && !wanted ? Optional.of(FeatureOwnerAction.KILL_SWITCH) : Optional.empty();
    }
}
