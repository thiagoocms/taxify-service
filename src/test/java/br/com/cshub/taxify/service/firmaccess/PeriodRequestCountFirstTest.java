package br.com.cshub.taxify.service.firmaccess;

import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.firmaccess.RecoveryTask;
import br.com.cshub.taxify.enumerated.RecoveryTaskOrigin;
import br.com.cshub.taxify.enumerated.RecoveryTaskSource;
import br.com.cshub.taxify.enumerated.RecoveryTaskStatus;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlProvider;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSide;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FirmCertificateRepository;
import br.com.cshub.taxify.repository.FirmSubscriptionRepository;
import br.com.cshub.taxify.repository.RecoveryTaskRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * N2-RN-10a (CA-N2-11): a "Buscar no SIEG" queued for a month the NSU reaches, in a firm with the NSU on, first only
 * counts and downloads nothing when no note is missing; with a shortfall, without a count, outside the reach or with the
 * NSU off, it downloads page by page as before.
 */
class PeriodRequestCountFirstTest {

    private static final LocalDate NOVEMBER = LocalDate.of(2026, 11, 1);

    private final RecoveryTaskRepository tasks = mock(RecoveryTaskRepository.class);
    private final FiscalXmlProvider provider = mock(FiscalXmlProvider.class);
    private final NsuModeService nsu = mock(NsuModeService.class);
    private final AccountingFirm firm = new AccountingFirm(UUID.randomUUID());
    private final Company company = new Company(UUID.randomUUID());
    private BlockedPeriodRecoveryService service;
    private RecoveryTask task;

    @BeforeEach
    void setUp() {
        company.setAccountingFirm(firm);
        service = new BlockedPeriodRecoveryService(tasks, mock(FirmSubscriptionRepository.class), mock(CompanyRepository.class),
                mock(SubscriptionRepository.class), mock(FirmCertificateRepository.class), mock(FirmEventService.class),
                new SaasProperties(), new MutableClock(LocalDateTime.of(2026, 11, 29, 10, 0)), mock(PlatformTransactionManager.class));
        service.setNsuModeService(nsu);
        task = new RecoveryTask(firm.getId(), company.getId(), RecoveryTaskSource.SIEG_NFE_RECEIVED, NOVEMBER, LocalDate.of(2026, 11, 29));
        ReflectionTestUtils.setField(task, "origin", RecoveryTaskOrigin.MANUAL_PERIOD);
        when(tasks.findFirstByCompanyIdAndStatusAndSourceInAndDeletedIsFalseOrderByPeriodStartAscSourceAsc(any(), any(), any()))
                .thenReturn(Optional.of(task));
        when(tasks.save(any(RecoveryTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(nsu.nsuOn(firm.getId())).thenReturn(true);
        when(nsu.reachMonths()).thenReturn(List.of(YearMonth.of(2026, 10), YearMonth.of(2026, 11)));
        when(provider.recoverPage(any(), any(), any(), any(), any(Integer.class)))
                .thenReturn(Optional.of(new FiscalXmlProvider.RecoveryPage(3, 3, true)));
    }

    @Test
    void nothingMissingClosesTheRequestWithoutADownload() {
        when(provider.countShortfall(company.getId(), FiscalXmlSide.RECEIVED, NOVEMBER, LocalDate.of(2026, 11, 29)))
                .thenReturn(Optional.of(0));

        service.runNextSiegStep(provider, company);

        assertThat(task.getStatus()).isEqualTo(RecoveryTaskStatus.DONE);
        assertThat(task.getLastError()).isEqualTo(BlockedPeriodRecoveryService.NOTHING_MISSING);
        verify(provider, never()).recoverPage(any(), any(), any(), any(), any(Integer.class));
    }

    @Test
    void aShortfallOrNoCountDownloadsAsBefore() {
        when(provider.countShortfall(any(), any(), any(), any())).thenReturn(Optional.of(2));
        service.runNextSiegStep(provider, company);
        verify(provider).recoverPage(company.getId(), FiscalXmlSide.RECEIVED, NOVEMBER, LocalDate.of(2026, 11, 29), 0);

        task.reopen();
        when(provider.countShortfall(any(), any(), any(), any())).thenReturn(Optional.empty());
        service.runNextSiegStep(provider, company);
        assertThat(task.getStatus()).isEqualTo(RecoveryTaskStatus.DONE);
        assertThat(task.getLastError()).isNull();
    }

    @Test
    void outsideTheReachWithTheNsuOffOrAnotherOriginItNeverCounts() {
        when(nsu.reachMonths()).thenReturn(List.of(YearMonth.of(2026, 12)));
        service.runNextSiegStep(provider, company);

        task.reopen();
        when(nsu.reachMonths()).thenReturn(List.of(YearMonth.of(2026, 11)));
        when(nsu.nsuOn(firm.getId())).thenReturn(false);
        service.runNextSiegStep(provider, company);

        task.reopen();
        when(nsu.nsuOn(firm.getId())).thenReturn(true);
        ReflectionTestUtils.setField(task, "origin", RecoveryTaskOrigin.NSU_GAP); // the NSU did not bring those
        service.runNextSiegStep(provider, company);

        verify(provider, never()).countShortfall(any(), any(), any(), any());
    }
}
