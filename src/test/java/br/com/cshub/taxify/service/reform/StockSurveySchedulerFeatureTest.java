package br.com.cshub.taxify.service.reform;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.FeatureFlagsProperties;
import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import br.com.cshub.taxify.config.StockSurveyProperties;
import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot;
import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot.State;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.enumerated.FeatureStage;
import br.com.cshub.taxify.repository.StockSurveySourceRepository;
import br.com.cshub.taxify.repository.StockSurveySourceRepository.CompanyRef;
import br.com.cshub.taxify.service.feature.FeatureCatalog;
import br.com.cshub.taxify.service.feature.FeatureContextResolver;
import br.com.cshub.taxify.service.feature.FeatureService;
import br.com.cshub.taxify.service.feature.FeatureSnapshotLoader;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.service.firmaccess.RoutineGate;
import br.com.cshub.taxify.service.routine.RoutineRunReservation;
import br.com.cshub.taxify.service.routine.RoutineRunReservation.Reservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The stock credit routine with the feature module on (spec 2026-11-29-rollout-funcionalidades-mvp, ROM-RN-07,
 * ROM-RN-09; CT-09, CT-23): the gate before the flag, the flag per firm in system context, the photo refreshed before
 * the run and the flag checked again before each batch - a kill switch that reaches the instance in the middle of the
 * run stops the next batches (CT-23 documents it: the batch already running finishes).
 */
class StockSurveySchedulerFeatureTest {

    private static final UUID CS_HUB = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID FIRM_A = UUID.fromString("11111111-1111-1111-1111-11111111111a");
    private static final UUID FIRM_B = UUID.fromString("22222222-2222-2222-2222-22222222222b");
    private static final UUID FIRM_C = UUID.fromString("33333333-3333-3333-3333-33333333333c");

    private final StockSurveyProperties stockProperties = new StockSurveyProperties();
    private final FeatureFlagsProperties flagsProperties = new FeatureFlagsProperties();
    private final StockSurveySourceRepository source = mock(StockSurveySourceRepository.class);
    private final StockSurveyCalculator calculator = mock(StockSurveyCalculator.class);
    private final RoutineRunReservation reservation = mock(RoutineRunReservation.class);
    private final FirmAccessService firmAccess = mock(FirmAccessService.class);
    private final FeatureSnapshotLoader loader = mock(FeatureSnapshotLoader.class);
    private final PlatformAdminService platformAdmin = mock(PlatformAdminService.class);
    private final List<List<UUID>> batches = new ArrayList<>();
    private FeatureService features;
    private StockSurveyScheduler scheduler;

    @BeforeEach
    void setUp() {
        stockProperties.setEnabled(true);
        stockProperties.setBatchSize(1);
        flagsProperties.setEnabled(true);
        when(platformAdmin.platformFirmId()).thenReturn(Optional.of(CS_HUB));
        features = new FeatureService(flagsProperties, new FeatureCatalog(new IbsCbsSimulationProperties(), stockProperties),
                loader, mock(FeatureContextResolver.class), platformAdmin);
        MutableClock clock = new MutableClock(LocalDateTime.of(2026, 12, 10, 6, 15));
        scheduler = new StockSurveyScheduler(stockProperties, source, calculator, reservation, firmAccess, clock, features);
        when(firmAccess.routineGate("stock-survey")).thenReturn(new RoutineGate("stock-survey", firm -> !firm.equals(FIRM_B)));
        when(reservation.reserve(eq(StockSurveyScheduler.ROUTINE), anyInt()))
                .thenReturn(Optional.of(new Reservation("r1", StockSurveyScheduler.ROUTINE, LocalDate.of(2026, 12, 10), false)));
        when(source.eligibleCompanies()).thenReturn(List.of(company(FIRM_A), company(FIRM_B), company(FIRM_C), company(FIRM_A),
                company(CS_HUB)));
        when(calculator.calculate(any())).thenAnswer(call -> {
            List<CompanyRef> batch = call.getArgument(0);
            batches.add(batch.stream().map(CompanyRef::firmId).toList());
            return new StockSurveyCalculator.BatchResult(batch.size(), 0);
        });
    }

    private static CompanyRef company(UUID firm) {
        return new CompanyRef(UUID.randomUUID(), firm, null);
    }

    private static FeatureFlagSnapshot photo(long revision, FeatureStage stage, boolean killSwitch, UUID... firms) {
        return new FeatureFlagSnapshot(revision, Map.of(FeatureKeys.STOCK_CREDIT,
                new State(FeatureKeys.STOCK_CREDIT, stage, killSwitch, Set.of(firms))));
    }

    /** CT-09: PILOT [A, B], B blocked - A and the platform firm; B cut by the gate, C by the flag. */
    @Test
    void theGateComesFirstAndTheFlagFiltersThePilot() {
        when(loader.revision()).thenReturn(4L);
        when(loader.load(4L)).thenReturn(photo(4, FeatureStage.PILOT, false, FIRM_A, FIRM_B));

        StockSurveyScheduler.RunSummary summary = scheduler.runOnce().orElseThrow();

        assertThat(batches).flatExtracting(firms -> firms).containsExactly(FIRM_A, FIRM_A, CS_HUB);
        assertThat(summary.companyCount()).isEqualTo(3);
        assertThat(summary.firmCount()).isEqualTo(2);
        assertThat(summary.skippedFirms()).as("only the gate's").isEqualTo(1);
        assertThat(features.revision()).as("the photo was refreshed before the run").isEqualTo(4L);
    }

    /** CT-23: the kill switch reaches the instance after the first batch - the next batches are skipped. */
    @Test
    void aKillSwitchInTheMiddleOfTheRunStopsTheNextBatches() {
        when(loader.revision()).thenReturn(1L);
        when(loader.load(1L)).thenReturn(photo(1, FeatureStage.GENERAL, false));
        when(loader.load(2L)).thenReturn(photo(2, FeatureStage.GENERAL, true));
        doAnswer(call -> {
            List<CompanyRef> batch = call.getArgument(0);
            batches.add(batch.stream().map(CompanyRef::firmId).toList());
            // the scheduled refresh of the photo runs while the first batch is calculated
            doReturn(2L).when(loader).revision();
            features.refresh();
            return new StockSurveyCalculator.BatchResult(batch.size(), 0);
        }).when(calculator).calculate(any());

        StockSurveyScheduler.RunSummary summary = scheduler.runOnce().orElseThrow();

        assertThat(batches).hasSize(1);
        assertThat(summary.companyCount()).isEqualTo(1);
    }

    /** ROM-RN-05: the ceiling off - the routine doesn't even start, as before. */
    @Test
    void theCeilingOffStopsTheRoutineBeforeAnything() {
        stockProperties.setEnabled(false);
        assertThat(scheduler.runOnce()).isEmpty();
        assertThat(batches).isEmpty();
    }
}
