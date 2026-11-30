package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.document.Document;
import br.com.cshub.taxify.domain.plan.Plan;
import br.com.cshub.taxify.domain.subscription.Subscription;
import br.com.cshub.taxify.domain.xml.FiscalXmlSyncControl;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.enumerated.DocumentTypeEnum;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.exception.SiegIntegrationException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlProvider;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSide;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncResult;
import br.com.cshub.taxify.integration.fiscalxml.PeriodDocumentType;
import br.com.cshub.taxify.integration.fiscalxml.PeriodDocumentsResult;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FiscalXmlSyncControlRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.capture.CaptureFailureClassifier;
import br.com.cshub.taxify.service.capture.CaptureStageRecorder;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import br.com.cshub.taxify.service.firmaccess.FirmAccessTestSupport;
import br.com.cshub.taxify.support.CurrentPlanStubs;
import br.com.cshub.taxify.support.InMemoryCaptureCounts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The CT-e and NFC-e stages of the period mode in the scheduler: off by default, the count of the NF-e side reused, a
 * failure recorded on the stage without stopping the NFS-e, and replaced by the NSU like the other stages.
 */
@ExtendWith(MockitoExtension.class)
class FiscalXmlSyncSchedulerPeriodDocumentsTest {

    @Mock
    private CompanyRepository companyRepository;
    @Mock
    private FiscalXmlSyncControlRepository syncControlRepository;
    @Mock
    private SubscriptionRepository subscriptionRepository;
    @Mock
    private FiscalXmlProvider provider;
    @Mock
    private CaptureStageRecorder recorder;

    private final InMemoryCaptureCounts counts = new InMemoryCaptureCounts();
    private FiscalXmlSyncProperties properties;
    private Company company;
    private FiscalXmlSyncControl control;
    /** Day 20: no previous month in the window. */
    private final LocalDate today = LocalDate.of(2026, 11, 20);

    @BeforeEach
    void setUp() {
        properties = new FiscalXmlSyncProperties();
        properties.setBatchSize(1);
        properties.setReferenceDate(today);
        company = new Company(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
        company.setDocument(new Document("11222333000181", DocumentTypeEnum.CNPJ));
        Plan plan = new Plan(UUID.randomUUID());
        plan.setServices(Set.of(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION));
        Subscription subscription = new Subscription(UUID.randomUUID());
        subscription.setPlan(plan);
        lenient().when(subscriptionRepository
                        .findFirstByCompanyIdAndDeletedIsFalseAndStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDateDesc(any(), any(), any()))
                .thenReturn(Optional.of(subscription));
        lenient().when(companyRepository.findAll()).thenReturn(List.of(company));
        lenient().when(syncControlRepository.findAllCompanyIds()).thenReturn(List.of(company.getId()));
        CurrentPlanStubs.fromPerCompanyStubs(subscriptionRepository, () -> List.of(company.getId()));
        control = new FiscalXmlSyncControl();
        control.setCompany(company);
        control.setReceivedEventsCheckedOn(today);
        control.setIssuedEventsCheckedOn(today);
        control.setServiceInvoicesCheckedOn(today);
        when(syncControlRepository.findAllWithCompany()).thenReturn(List.of(control));
    }

    private FiscalXmlSyncScheduler scheduler() {
        return new FiscalXmlSyncScheduler(companyRepository, syncControlRepository, subscriptionRepository, Map.of("sieg", provider),
                properties, FirmAccessTestSupport.allowAll(), null, Clock.system(ZoneId.of("America/Recife")), recorder, null,
                counts.service());
    }

    /** The NF-e side answered SIEG's count: 3 CT-e and 0 NFC-e for the issued side, 1 CT-e and 2 NFC-e received. */
    private void nfeSidesCounted() {
        when(provider.sync(any())).thenAnswer(call -> {
            FiscalXmlSide side = ((br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncRequest) call.getArgument(0)).side();
            return side == FiscalXmlSide.ISSUED ? new FiscalXmlSyncResult(0, 0, 0, false, 0, 3, 0)
                    : new FiscalXmlSyncResult(0, 0, 0, false, 0, 1, 2);
        });
    }

    @Test
    void offByDefaultNothingIsAskedNorRecorded() {
        nfeSidesCounted();

        scheduler().syncAllCompanies();

        verify(provider, never()).syncPeriodDocuments(any(), any(), any(), any(), any(), any());
        verify(recorder, never()).success(any(), eq(CaptureStage.SIEG_CTE));
        verify(recorder, never()).success(any(), eq(CaptureStage.SIEG_NFCE));
    }

    @Test
    void eachSideReusesTheCountTheNfeSideGotAndTheStageRecordsItsResult() {
        properties.setPeriodCteEnabled(true);
        properties.setPeriodNfceEnabled(true);
        nfeSidesCounted();
        when(provider.syncPeriodDocuments(any(), any(), any(), any(), any(), any()))
                .thenReturn(new PeriodDocumentsResult(2, 0, false, true));

        scheduler().syncAllCompanies();

        LocalDate from = today.withDayOfMonth(1);
        verify(provider).syncPeriodDocuments(company.getId(), PeriodDocumentType.CTE, FiscalXmlSide.ISSUED, from, today, 3);
        verify(provider).syncPeriodDocuments(company.getId(), PeriodDocumentType.CTE, FiscalXmlSide.RECEIVED, from, today, 1);
        verify(provider).syncPeriodDocuments(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, from, today, 0);
        verify(provider).syncPeriodDocuments(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.RECEIVED, from, today, 2);
        verify(recorder).success(company.getId(), CaptureStage.SIEG_CTE);
        verify(recorder).success(company.getId(), CaptureStage.SIEG_NFCE);
        // the daily sweep of their events, once a day per type
        verify(provider, times(2)).refreshPeriodDocumentEvents(eq(company.getId()), eq(PeriodDocumentType.CTE), any(),
                eq(today.minusDays(2)), eq(today));
        verify(syncControlRepository).markCteEventsChecked(control.getId(), today);
        verify(syncControlRepository).markNfceEventsChecked(control.getId(), today);
    }

    @Test
    void aSkippedNfeSideLeavesTheCountUnknownAndTheEarlyDaysAlsoCheckThePreviousMonth() {
        properties.setPeriodCteEnabled(true);
        properties.setReferenceDate(LocalDate.of(2026, 11, 5));
        control.setCteEventsCheckedOn(LocalDate.of(2026, 11, 5));
        // both NF-e sides up to date today: skipped without a call, so no count of this attempt
        for (CaptureSide side : CaptureSide.values()) {
            counts.seed(company, side, YearMonth.of(2026, 11), 5, 5, LocalDateTime.of(2026, 11, 5, 8, 0));
        }
        when(provider.syncPeriodDocuments(any(), any(), any(), any(), any(), any())).thenReturn(PeriodDocumentsResult.NOTHING);

        scheduler().syncAllCompanies();

        verify(provider).syncPeriodDocuments(eq(company.getId()), eq(PeriodDocumentType.CTE), eq(FiscalXmlSide.ISSUED),
                eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 5)), isNull());
        verify(provider).syncPeriodDocuments(eq(company.getId()), eq(PeriodDocumentType.CTE), eq(FiscalXmlSide.RECEIVED),
                eq(LocalDate.of(2026, 10, 1)), eq(LocalDate.of(2026, 10, 31)), isNull());
        verify(provider, never()).refreshPeriodDocumentEvents(any(), any(), any(), any(), any());
        verify(provider, never()).sync(any());
        verify(recorder).success(company.getId(), CaptureStage.SIEG_CTE);
    }

    @Test
    void aWarningOfTheCountOrOfUnreadableFilesIsKeptOnTheStage() {
        properties.setPeriodCteEnabled(true);
        properties.setPeriodNfceEnabled(true);
        nfeSidesCounted();
        when(provider.syncPeriodDocuments(any(), eq(PeriodDocumentType.CTE), any(), any(), any(), any()))
                .thenReturn(new PeriodDocumentsResult(1, 0, true, true));
        when(provider.syncPeriodDocuments(any(), eq(PeriodDocumentType.NFCE), any(), any(), any(), any()))
                .thenReturn(new PeriodDocumentsResult(1, 2, false, true));

        scheduler().syncAllCompanies();

        verify(recorder).success(company.getId(), CaptureStage.SIEG_CTE, CaptureFailureCode.SIEG_COUNT_FAILED, null);
        verify(recorder).success(company.getId(), CaptureStage.SIEG_NFCE, CaptureFailureCode.XML_PARSE_ERRORS, 4);
    }

    @Test
    void aFailureIsRecordedOnTheStageAndNeverStopsTheNfse() {
        properties.setPeriodNfceEnabled(true);
        control.setServiceInvoicesCheckedOn(null);
        nfeSidesCounted();
        when(provider.syncPeriodDocuments(any(), any(), any(), any(), any(), any()))
                .thenThrow(new SiegIntegrationException("error.sieg.integration.failed", "x", 429));

        scheduler().syncAllCompanies();

        ArgumentCaptor<CaptureFailureClassifier.Classified> classified = ArgumentCaptor.forClass(CaptureFailureClassifier.Classified.class);
        verify(recorder).failure(eq(company.getId()), eq(CaptureStage.SIEG_NFCE), classified.capture());
        assertThat(classified.getValue().code()).isEqualTo(CaptureFailureCode.SIEG_RATE_LIMITED);
        // the first side's failure stops the stage for this attempt: the other side is not asked
        verify(provider, times(1)).syncPeriodDocuments(any(), any(), any(), any(), any(), any());
        verify(provider).syncServiceInvoices(eq(company.getId()), any(), any());
        verify(recorder).success(company.getId(), CaptureStage.SIEG_NFSE);
    }

    @Test
    void aProviderWithoutTheTypeRecordsNothing() {
        properties.setPeriodCteEnabled(true);
        nfeSidesCounted();
        when(provider.syncPeriodDocuments(any(), any(), any(), any(), any(), any())).thenReturn(null);

        scheduler().syncAllCompanies();

        verify(recorder, never()).success(any(), eq(CaptureStage.SIEG_CTE));
        verify(recorder, never()).success(any(), eq(CaptureStage.SIEG_CTE), any(), any());
        verify(provider, never()).refreshPeriodDocumentEvents(any(), any(), any(), any(), any());
    }

    @Test
    void aFirmInTheNsuModeNeitherAsksNorKeepsAnOpenFailureOfTheStages() {
        properties.setPeriodCteEnabled(true);
        properties.setPeriodNfceEnabled(true);
        UUID firmId = UUID.fromString("00000000-0000-0000-0000-0000000000f2");
        company.setAccountingFirm(new AccountingFirm(firmId));
        NsuModeService nsu = mock(NsuModeService.class);
        when(nsu.firmsReplacingPeriod()).thenReturn(Set.of(firmId));
        FiscalXmlSyncScheduler scheduler = scheduler();
        scheduler.setNsuModeService(nsu);

        scheduler.syncAllCompanies();

        assertThat(FiscalXmlSyncScheduler.STAGES_REPLACED_BY_NSU).contains(CaptureStage.SIEG_CTE, CaptureStage.SIEG_NFCE);
        verify(recorder).closeFailure(company.getId(), CaptureStage.SIEG_CTE, CaptureFailureCode.SIEG_REPLACED_BY_NSU);
        verify(recorder).closeFailure(company.getId(), CaptureStage.SIEG_NFCE, CaptureFailureCode.SIEG_REPLACED_BY_NSU);
        verify(provider, never()).syncPeriodDocuments(any(), any(), any(), any(), any(), any());
        verify(provider, never()).refreshPeriodDocumentEvents(any(), any(), any(), any(), any());
    }
}
