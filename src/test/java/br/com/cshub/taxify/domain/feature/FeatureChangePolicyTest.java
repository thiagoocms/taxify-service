package br.com.cshub.taxify.domain.feature;

import br.com.cshub.taxify.enumerated.FeatureOwnerAction;
import br.com.cshub.taxify.enumerated.FeatureStage;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROM-RN-04 with Tony's decisions (P-ROM-02 b, P-ROM-03 a): entering or leaving GENERAL is the owner's for any feature;
 * any admin turns a kill switch on; releasing the kill switch of a feature that requires the owner is the owner's.
 */
class FeatureChangePolicyTest {

    @Test
    void enteringOrLeavingGeneralIsTheOwnersOnly() {
        assertThat(FeatureChangePolicy.ownerActionForStage(FeatureStage.PILOT, FeatureStage.GENERAL))
                .contains(FeatureOwnerAction.STAGE_GENERAL);
        assertThat(FeatureChangePolicy.ownerActionForStage(FeatureStage.GENERAL, FeatureStage.PILOT))
                .contains(FeatureOwnerAction.STAGE_GENERAL);
        assertThat(FeatureChangePolicy.ownerActionForStage(FeatureStage.GENERAL, FeatureStage.DEPRECATED))
                .contains(FeatureOwnerAction.STAGE_GENERAL);
        assertThat(FeatureChangePolicy.ownerActionForStage(null, FeatureStage.GENERAL)).contains(FeatureOwnerAction.STAGE_GENERAL);
        assertThat(FeatureChangePolicy.ownerActionForStage(FeatureStage.GENERAL, FeatureStage.GENERAL)).isEmpty();
        for (FeatureStage from : new FeatureStage[]{FeatureStage.DEVELOPMENT, FeatureStage.INTERNAL, FeatureStage.PILOT,
                FeatureStage.BETA, FeatureStage.DEPRECATED}) {
            for (FeatureStage to : new FeatureStage[]{FeatureStage.DEVELOPMENT, FeatureStage.INTERNAL, FeatureStage.PILOT,
                    FeatureStage.BETA, FeatureStage.DEPRECATED}) {
                assertThat(FeatureChangePolicy.ownerActionForStage(from, to)).as(from + "→" + to).isEmpty();
            }
        }
    }

    @Test
    void anyAdminTurnsTheKillSwitchOnOnlyTheOwnerReleasesTheSensitiveOnes() {
        assertThat(FeatureChangePolicy.ownerActionForKillSwitch(true, false, true)).isEmpty();
        assertThat(FeatureChangePolicy.ownerActionForKillSwitch(true, true, false)).contains(FeatureOwnerAction.KILL_SWITCH);
        assertThat(FeatureChangePolicy.ownerActionForKillSwitch(false, true, false)).isEmpty();
        assertThat(FeatureChangePolicy.ownerActionForKillSwitch(false, false, true)).isEmpty();
        assertThat(FeatureChangePolicy.ownerActionForKillSwitch(true, true, true)).isEmpty();
    }
}
