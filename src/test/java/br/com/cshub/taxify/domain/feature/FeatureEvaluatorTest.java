package br.com.cshub.taxify.domain.feature;

import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot.State;
import br.com.cshub.taxify.enumerated.FeatureEffectiveSummary;
import br.com.cshub.taxify.enumerated.FeatureStage;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROM-RN-02, ROM-RN-05, ROM-RN-06, ROM-RN-10 (spec 2026-11-29-rollout-funcionalidades-mvp, CT-01 to CT-08, CT-20,
 * CT-21). Fictitious firms: A {@code 11111111-...-a}, B {@code 22222222-...-b}, CS Hub {@code 00000000-...-c}.
 */
class FeatureEvaluatorTest {

    static final UUID FIRM_A = UUID.fromString("11111111-1111-1111-1111-11111111111a");
    static final UUID FIRM_B = UUID.fromString("22222222-2222-2222-2222-22222222222b");
    static final UUID CS_HUB = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    static final String KEY = FeatureKeys.IBS_CBS_CALCULATOR;

    private final FeatureEvaluator evaluator = new FeatureEvaluator(CS_HUB);
    private final AtomicBoolean ceiling = new AtomicBoolean(true);
    private final FeatureDefinition calculator = new FeatureDefinition(KEY, "taxify", false,
            "TAXIFY_IBSCBS_SIMULATION_ENABLED", ceiling::get, true);
    private final FeatureDefinition menu = FeatureDefinition.withoutCeiling(FeatureKeys.MENU_CTE, "taxify", true, false);

    private final FeatureContext platformAdmin = FeatureContext.user(UUID.randomUUID(), CS_HUB, true);
    private final FeatureContext csHubAdminNotListed = FeatureContext.user(UUID.randomUUID(), CS_HUB, false);
    private final FeatureContext userA = FeatureContext.user(UUID.randomUUID(), FIRM_A, false);
    private final FeatureContext userB = FeatureContext.user(UUID.randomUUID(), FIRM_B, false);

    private static FeatureFlagSnapshot snapshot(FeatureStage stage, boolean killSwitch, UUID... firms) {
        return new FeatureFlagSnapshot(7, Map.of(KEY, new State(KEY, stage, killSwitch, Set.of(firms)),
                FeatureKeys.MENU_CTE, new State(FeatureKeys.MENU_CTE, stage, killSwitch, Set.of(firms))));
    }

    private boolean on(FeatureFlagSnapshot snapshot, FeatureContext context) {
        return evaluator.evaluate(calculator, true, snapshot, context);
    }

    /** CT-01, CA-01: module off - only the ceiling counts, whatever the stage. */
    @Test
    void withTheModuleOffOnlyTheCeilingCounts() {
        FeatureFlagSnapshot development = snapshot(FeatureStage.DEVELOPMENT, true);
        assertThat(evaluator.evaluate(calculator, false, development, userB)).isTrue();
        assertThat(evaluator.evaluate(calculator, false, null, FeatureContext.anonymous())).isTrue();
        ceiling.set(false);
        assertThat(evaluator.evaluate(calculator, false, snapshot(FeatureStage.GENERAL, false), platformAdmin)).isFalse();
        assertThat(evaluator.evaluate(menu, false, null, userB)).isTrue();
    }

    /** CT-02: DEVELOPMENT - the platform admin sees; an ADMIN of the CS Hub that is not in the list does not. */
    @Test
    void developmentIsForThePlatformAdminsOnly() {
        FeatureFlagSnapshot development = snapshot(FeatureStage.DEVELOPMENT, false);
        assertThat(on(development, platformAdmin)).isTrue();
        assertThat(on(development, csHubAdminNotListed)).isFalse();
        assertThat(on(development, userA)).isFalse();
    }

    /** CT-03: INTERNAL - every user of the CS Hub, nobody of A. */
    @Test
    void internalIsForThePlatformFirm() {
        FeatureFlagSnapshot internal = snapshot(FeatureStage.INTERNAL, false);
        assertThat(on(internal, csHubAdminNotListed)).isTrue();
        assertThat(on(internal, platformAdmin)).isTrue();
        assertThat(on(internal, userA)).isFalse();
    }

    /** CT-04, CT-05: PILOT and BETA [A] - A and the CS Hub see, B does not. */
    @Test
    void pilotAndBetaAreForThePlatformFirmAndTheList() {
        for (FeatureStage stage : new FeatureStage[]{FeatureStage.PILOT, FeatureStage.BETA}) {
            FeatureFlagSnapshot pilot = snapshot(stage, false, FIRM_A);
            assertThat(on(pilot, userA)).as(stage.name()).isTrue();
            assertThat(on(pilot, csHubAdminNotListed)).as(stage.name()).isTrue();
            assertThat(on(pilot, userB)).as(stage.name()).isFalse();
            assertThat(on(pilot, FeatureContext.anonymous())).as(stage.name()).isFalse();
        }
    }

    /** The list is kept in every stage but counts only in PILOT and BETA (ROM-RN-02). */
    @Test
    void theListCountsOnlyInPilotAndBeta() {
        assertThat(on(snapshot(FeatureStage.DEVELOPMENT, false, FIRM_A), userA)).isFalse();
        assertThat(on(snapshot(FeatureStage.INTERNAL, false, FIRM_A), userA)).isFalse();
        assertThat(on(snapshot(FeatureStage.GENERAL, false), userB)).isTrue();
    }

    /** CT-06: DEPRECATED with the ceiling on - not even the platform admin. */
    @Test
    void deprecatedIsForNobody() {
        assertThat(on(snapshot(FeatureStage.DEPRECATED, false, FIRM_A), platformAdmin)).isFalse();
        assertThat(on(snapshot(FeatureStage.DEPRECATED, false, FIRM_A), userA)).isFalse();
    }

    /** CT-07: the kill switch in GENERAL - nobody, not even the platform. */
    @Test
    void theKillSwitchTurnsItOffForEveryone() {
        FeatureFlagSnapshot killed = snapshot(FeatureStage.GENERAL, true);
        assertThat(on(killed, platformAdmin)).isFalse();
        assertThat(on(killed, userA)).isFalse();
        assertThat(evaluator.evaluate(calculator, true, killed, FeatureContext.system(CS_HUB))).isFalse();
    }

    /** CA-03: GENERAL with the ceiling off - off for everyone. */
    @Test
    void theCeilingCapsEveryStage() {
        ceiling.set(false);
        assertThat(on(snapshot(FeatureStage.GENERAL, false), platformAdmin)).isFalse();
        assertThat(on(snapshot(FeatureStage.PILOT, false, FIRM_A), userA)).isFalse();
    }

    /** CT-08 (ROM-RN-06): a routine without a user - DEVELOPMENT and INTERNAL only for the platform firm. */
    @Test
    void theSystemContextHasOnlyTheFirm() {
        assertThat(on(snapshot(FeatureStage.DEVELOPMENT, false), FeatureContext.system(CS_HUB))).isTrue();
        assertThat(on(snapshot(FeatureStage.DEVELOPMENT, false), FeatureContext.system(FIRM_A))).isFalse();
        assertThat(on(snapshot(FeatureStage.INTERNAL, false), FeatureContext.system(CS_HUB))).isTrue();
        assertThat(on(snapshot(FeatureStage.INTERNAL, false), FeatureContext.system(FIRM_A))).isFalse();
        assertThat(on(snapshot(FeatureStage.PILOT, false, FIRM_A), FeatureContext.system(FIRM_A))).isTrue();
        assertThat(on(snapshot(FeatureStage.PILOT, false, FIRM_A), FeatureContext.system(FIRM_B))).isFalse();
        assertThat(FeatureContext.system(FIRM_A).targetingKey()).isNull();
    }

    /** CT-20, CT-21 (ROM-RN-10): without a photo or without the row - ceiling AND failValue. */
    @Test
    void withoutAPhotoOrARowTheFailValueCounts() {
        assertThat(on(null, platformAdmin)).isFalse();
        assertThat(evaluator.evaluate(menu, true, null, userB)).isTrue();
        FeatureFlagSnapshot withoutTheRow = new FeatureFlagSnapshot(3, Map.of());
        assertThat(on(withoutTheRow, platformAdmin)).isFalse();
        assertThat(evaluator.evaluate(menu, true, withoutTheRow, userB)).isTrue();
        assertThat(FeatureEvaluator.safeValue(menu)).isTrue();
        assertThat(FeatureEvaluator.safeValue(calculator)).isFalse();
    }

    /** A stage the code doesn't know reads as null: off. No platform firm configured: nobody is internal. */
    @Test
    void anUnknownStageIsOffAndWithoutThePlatformFirmNobodyIsInternal() {
        FeatureFlagSnapshot unknown = new FeatureFlagSnapshot(1, Map.of(KEY, new State(KEY, null, false, Set.of())));
        assertThat(on(unknown, platformAdmin)).isFalse();
        FeatureEvaluator noPlatformFirm = new FeatureEvaluator(null);
        assertThat(noPlatformFirm.evaluate(calculator, true, snapshot(FeatureStage.INTERNAL, false), csHubAdminNotListed)).isFalse();
    }

    @Test
    void theSummaryFollowsModuleCeilingKillSwitchAndStage() {
        assertThat(FeatureEvaluator.summary(false, true, true, FeatureStage.GENERAL, false)).isEqualTo(FeatureEffectiveSummary.OFF_BY_MODULE);
        assertThat(FeatureEvaluator.summary(true, true, false, FeatureStage.GENERAL, false)).isEqualTo(FeatureEffectiveSummary.OFF_BY_CEILING);
        assertThat(FeatureEvaluator.summary(true, true, true, FeatureStage.GENERAL, true)).isEqualTo(FeatureEffectiveSummary.OFF_BY_KILL_SWITCH);
        assertThat(FeatureEvaluator.summary(true, true, true, FeatureStage.DEPRECATED, false)).isEqualTo(FeatureEffectiveSummary.OFF_DEPRECATED);
        assertThat(FeatureEvaluator.summary(true, false, true, FeatureStage.GENERAL, false)).isEqualTo(FeatureEffectiveSummary.OFF_DEPRECATED);
        assertThat(FeatureEvaluator.summary(true, true, true, FeatureStage.DEVELOPMENT, false)).isEqualTo(FeatureEffectiveSummary.PLATFORM_ONLY);
        assertThat(FeatureEvaluator.summary(true, true, true, FeatureStage.INTERNAL, false)).isEqualTo(FeatureEffectiveSummary.PLATFORM_ONLY);
        assertThat(FeatureEvaluator.summary(true, true, true, FeatureStage.BETA, false)).isEqualTo(FeatureEffectiveSummary.PILOT);
        assertThat(FeatureEvaluator.summary(true, true, true, FeatureStage.GENERAL, false)).isEqualTo(FeatureEffectiveSummary.ALL);
    }

    /** ROM-RN-01: {@code <application>.<area>.<name>}, lower case, [a-z0-9.-], up to 100 characters. */
    @Test
    void theKeyFollowsTheFormat() {
        assertThat(new FeatureDefinition("taxify.reform.stock-credit", "taxify", false, null, null, false).ceilingValue()).isTrue();
        for (String bad : new String[]{"taxify.menu", "Taxify.menu.cte", "taxify.menu.c_te", "other.menu.cte",
                "taxify.menu." + "x".repeat(100)}) {
            assertThatThrownBy(() -> FeatureDefinition.withoutCeiling(bad, "taxify", true, false)).as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(FeatureStage.parse(" pilot ")).contains(FeatureStage.PILOT);
        assertThat(FeatureStage.parse("SOMETHING")).isEmpty();
        assertThat(FeatureStage.parse(null)).isEmpty();
    }
}
