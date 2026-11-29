package br.com.cshub.taxify.domain.feature;

import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot.State;
import br.com.cshub.taxify.enumerated.FeatureEffectiveSummary;
import br.com.cshub.taxify.enumerated.FeatureStage;

import java.util.UUID;

/**
 * The evaluation of a feature (ROM-RN-02, ROM-RN-05, ROM-RN-06, ROM-RN-10): pure, no I/O.
 * <pre>
 *   on = module on ? (ceiling AND NOT kill switch AND audience of the stage) : ceiling
 * </pre>
 * Without a photo (the startup never read the database) or without the feature's row: {@code ceiling AND failValue}.
 */
public final class FeatureEvaluator {

    private final UUID platformFirmId;

    /** @param platformFirmId {@code PLATFORM_FIRM_ID}; {@code null} = no platform firm (nobody is internal) */
    public FeatureEvaluator(UUID platformFirmId) {
        this.platformFirmId = platformFirmId;
    }

    public boolean evaluate(FeatureDefinition definition, boolean moduleEnabled, FeatureFlagSnapshot snapshot,
                            FeatureContext context) {
        boolean ceiling = definition.ceilingValue();
        if (!moduleEnabled) {
            return ceiling;
        }
        if (!ceiling) {
            return false;
        }
        if (snapshot == null) {
            return definition.failValue();
        }
        return snapshot.find(definition.key())
                .map(state -> !state.killSwitch() && inAudience(state, context))
                .orElse(definition.failValue());
    }

    /** ROM-RN-02 with the context of ROM-RN-06. */
    public boolean inAudience(State state, FeatureContext context) {
        FeatureStage stage = state.stage();
        if (stage == null) {
            return false;
        }
        boolean platformFirm = isPlatformFirm(context.firmId());
        return switch (stage) {
            case DEVELOPMENT -> context.system() ? platformFirm : context.platformAdmin();
            case INTERNAL -> platformFirm;
            case PILOT, BETA -> platformFirm || (context.firmId() != null && state.firmIds().contains(context.firmId()));
            case GENERAL -> true;
            case DEPRECATED -> false;
        };
    }

    /** The value when the evaluation itself fails (ROM-RN-10): never more than the ceiling. */
    public static boolean safeValue(FeatureDefinition definition) {
        try {
            return definition.ceilingValue() && definition.failValue();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * The console's badge: the module, then the ceiling, the kill switch and the stage. A row the code no longer declares
     * is always off ({@code OFF_DEPRECATED}).
     */
    public static FeatureEffectiveSummary summary(boolean moduleEnabled, boolean inCode, boolean ceiling, FeatureStage stage,
                                                  boolean killSwitch) {
        if (!moduleEnabled) {
            return FeatureEffectiveSummary.OFF_BY_MODULE;
        }
        if (!inCode || stage == null) {
            return FeatureEffectiveSummary.OFF_DEPRECATED;
        }
        if (!ceiling) {
            return FeatureEffectiveSummary.OFF_BY_CEILING;
        }
        if (killSwitch) {
            return FeatureEffectiveSummary.OFF_BY_KILL_SWITCH;
        }
        return switch (stage) {
            case DEVELOPMENT, INTERNAL -> FeatureEffectiveSummary.PLATFORM_ONLY;
            case PILOT, BETA -> FeatureEffectiveSummary.PILOT;
            case GENERAL -> FeatureEffectiveSummary.ALL;
            case DEPRECATED -> FeatureEffectiveSummary.OFF_DEPRECATED;
        };
    }

    private boolean isPlatformFirm(UUID firmId) {
        return platformFirmId != null && platformFirmId.equals(firmId);
    }
}
