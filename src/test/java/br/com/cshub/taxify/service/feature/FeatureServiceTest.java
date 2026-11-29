package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.FeatureFlagsProperties;
import br.com.cshub.taxify.domain.feature.FeatureContext;
import br.com.cshub.taxify.domain.feature.FeatureDefinition;
import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot;
import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot.State;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.enumerated.FeatureStage;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The photo and its refresh (ROM-RN-08, ROM-RN-10; CT-19, CT-20, CT-21): one query per refresh when nothing moved, the
 * last good photo kept when the database fails, {@code ceiling AND failValue} without a photo, the logs of section 9 with
 * ids and classes only.
 */
class FeatureServiceTest {

    private static final UUID CS_HUB = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID FIRM_A = UUID.fromString("11111111-1111-1111-1111-11111111111a");

    private final FeatureFlagsProperties properties = new FeatureFlagsProperties();
    private final AtomicBoolean calculatorCeiling = new AtomicBoolean(true);
    private final FeatureCatalog catalog = new FeatureCatalog(List.of(
            new FeatureDefinition(FeatureKeys.IBS_CBS_CALCULATOR, "taxify", false, "TAXIFY_IBSCBS_SIMULATION_ENABLED",
                    calculatorCeiling::get, true),
            new FeatureDefinition(FeatureKeys.STOCK_CREDIT, "taxify", false, "TAXIFY_STOCK_SURVEY_ENABLED", () -> true, true),
            FeatureDefinition.withoutCeiling(FeatureKeys.MENU_NFCE, "taxify", true, false),
            FeatureDefinition.withoutCeiling(FeatureKeys.MENU_CTE, "taxify", true, false)));
    private final FeatureSnapshotLoader loader = mock(FeatureSnapshotLoader.class);
    private final FeatureContextResolver resolver = mock(FeatureContextResolver.class);
    private final PlatformAdminService platformAdmin = mock(PlatformAdminService.class);
    private FeatureService service;

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(FeatureService.class);

    @BeforeEach
    void setUp() {
        when(platformAdmin.platformFirmId()).thenReturn(Optional.of(CS_HUB));
        service = new FeatureService(properties, catalog, loader, resolver, platformAdmin);
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
    }

    private static FeatureFlagSnapshot photo(long revision, FeatureStage calculatorStage, UUID... firms) {
        return new FeatureFlagSnapshot(revision, Map.of(
                FeatureKeys.IBS_CBS_CALCULATOR, new State(FeatureKeys.IBS_CBS_CALCULATOR, calculatorStage, false, Set.of(firms)),
                FeatureKeys.MENU_NFCE, new State(FeatureKeys.MENU_NFCE, FeatureStage.GENERAL, false, Set.of()),
                FeatureKeys.MENU_CTE, new State(FeatureKeys.MENU_CTE, FeatureStage.GENERAL, false, Set.of())));
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    /** CA-01: module off - the ceilings, nothing read (no query, no user). */
    @Test
    void withTheModuleOffNothingIsReadAndOnlyTheCeilingCounts() {
        assertThat(service.refresh()).isFalse();
        assertThat(service.isEnabledForCurrentUser(FeatureKeys.IBS_CBS_CALCULATOR)).isTrue();
        calculatorCeiling.set(false);
        assertThat(service.evaluateAll("taxify", FeatureContext.anonymous())).containsExactly(
                Map.entry(FeatureKeys.MENU_CTE, true), Map.entry(FeatureKeys.MENU_NFCE, true),
                Map.entry(FeatureKeys.IBS_CBS_CALCULATOR, false), Map.entry(FeatureKeys.STOCK_CREDIT, true));
        verifyNoInteractions(loader, resolver);
        assertThat(service.revision()).isZero();
    }

    /** CT-20: the startup could not read the database - calculator and stock credit off, menus on. */
    @Test
    void withoutAPhotoTheFailValuesCount() {
        properties.setEnabled(true);
        when(loader.revision()).thenThrow(new DataAccessResourceFailureException("down"));
        assertThat(service.refresh()).isFalse();
        assertThat(service.evaluateAll("taxify", FeatureContext.user(UUID.randomUUID(), CS_HUB, true))).containsExactly(
                Map.entry(FeatureKeys.MENU_CTE, true), Map.entry(FeatureKeys.MENU_NFCE, true),
                Map.entry(FeatureKeys.IBS_CBS_CALCULATOR, false), Map.entry(FeatureKeys.STOCK_CREDIT, false));
        assertThat(messages()).contains("feature.flags.reload.failed revision=null errorClass=DataAccessResourceFailureException");
    }

    /** CT-19, CA-09: the database fails at the refresh - the photo of revision 7 stays; back to normal at the next read. */
    @Test
    void aFailedRefreshKeepsTheLastGoodPhoto() {
        properties.setEnabled(true);
        when(loader.revision()).thenReturn(7L);
        when(loader.load(7L)).thenReturn(photo(7, FeatureStage.PILOT, FIRM_A));
        assertThat(service.refresh()).isTrue();
        FeatureContext userA = FeatureContext.user(UUID.randomUUID(), FIRM_A, false);
        assertThat(service.isEnabled(FeatureKeys.IBS_CBS_CALCULATOR, userA)).isTrue();

        when(loader.revision()).thenThrow(new DataAccessResourceFailureException("down"));
        assertThat(service.refresh()).isFalse();
        assertThat(service.revision()).isEqualTo(7L);
        assertThat(service.isEnabled(FeatureKeys.IBS_CBS_CALCULATOR, userA)).isTrue();
        assertThat(messages()).contains("feature.flags.reload.failed revision=7 errorClass=DataAccessResourceFailureException");

        doReturn(8L).when(loader).revision();
        when(loader.load(8L)).thenReturn(photo(8, FeatureStage.DEVELOPMENT));
        assertThat(service.refresh()).isTrue();
        assertThat(service.isEnabled(FeatureKeys.IBS_CBS_CALCULATOR, userA)).isFalse();
    }

    /** ROM-RN-08: the same revision - one query (the counter) and no reload. */
    @Test
    void theSameRevisionReloadsNothing() {
        properties.setEnabled(true);
        when(loader.revision()).thenReturn(3L);
        when(loader.load(3L)).thenReturn(photo(3, FeatureStage.GENERAL));
        service.refresh();
        assertThat(service.refresh()).isFalse();
        assertThat(service.refresh()).isFalse();
        verify(loader, times(3)).revision();
        verify(loader, times(1)).load(anyLong());
        assertThat(messages()).anyMatch(m -> m.startsWith("feature.flags.reloaded revision=3 flags=3 firms=0 durationMs="));
    }

    /** CT-21: a key of the code without a row - its fail value, and feature.catalog.missing at the reload (not per call). */
    @Test
    void aKeyWithoutARowUsesItsFailValueAndIsLogged() {
        properties.setEnabled(true);
        when(loader.revision()).thenReturn(2L);
        when(loader.load(2L)).thenReturn(photo(2, FeatureStage.GENERAL));
        service.refresh();
        assertThat(service.isEnabled(FeatureKeys.STOCK_CREDIT, FeatureContext.user(UUID.randomUUID(), CS_HUB, true))).isFalse();
        service.isEnabled(FeatureKeys.STOCK_CREDIT, FeatureContext.anonymous());
        assertThat(messages()).containsOnlyOnce("feature.catalog.missing key=" + FeatureKeys.STOCK_CREDIT);
        assertThat(service.isEnabled("taxify.menu.unknown", FeatureContext.anonymous())).isFalse();
    }

    /** ROM-RN-10: an exception in the evaluation - ceiling AND failValue, feature.evaluation.failed. */
    @Test
    void anExceptionInTheEvaluationGivesTheSafeValue() {
        properties.setEnabled(true);
        when(loader.revision()).thenReturn(1L);
        when(loader.load(1L)).thenReturn(photo(1, FeatureStage.GENERAL));
        service.refresh();
        FeatureCatalog broken = new FeatureCatalog(List.of(new FeatureDefinition(FeatureKeys.MENU_NFCE, "taxify", true,
                "SOME_VARIABLE", () -> {
                    throw new IllegalStateException("boom");
                }, false)));
        FeatureService brokenService = new FeatureService(properties, broken, loader, resolver, platformAdmin);
        brokenService.refresh();
        assertThat(brokenService.isEnabled(FeatureKeys.MENU_NFCE, FeatureContext.anonymous())).isFalse();
        assertThat(logs.list.stream().map(ILoggingEvent::getFormattedMessage))
                .contains("feature.evaluation.failed key=" + FeatureKeys.MENU_NFCE + " errorClass=IllegalStateException");
    }

    /** The current user's context is read only with the module on (ROM-RN-06). */
    @Test
    void theCurrentUserIsReadOnlyWithTheModuleOn() {
        properties.setEnabled(true);
        when(loader.revision()).thenReturn(1L);
        when(loader.load(1L)).thenReturn(photo(1, FeatureStage.PILOT, FIRM_A));
        service.refresh();
        when(resolver.current()).thenReturn(FeatureContext.user(UUID.randomUUID(), FIRM_A, false));
        assertThat(service.isEnabledForCurrentUser(FeatureKeys.IBS_CBS_CALCULATOR)).isTrue();
        verify(resolver).current();

        properties.setEnabled(false);
        service.isEnabledForCurrentUser(FeatureKeys.IBS_CBS_CALCULATOR);
        verify(resolver, times(1)).current();
        verify(loader, never()).load(2L);
    }

    @Test
    void theRefreshIntervalIsAtLeastFiveSeconds() {
        properties.setRefreshSeconds(1);
        assertThat(properties.effectiveRefreshSeconds()).isEqualTo(5);
        properties.setRefreshSeconds(15);
        assertThat(properties.effectiveRefreshSeconds()).isEqualTo(15);
    }
}
