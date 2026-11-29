package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.xml.FiscalXmlSyncControl;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlProvider;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSide;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FiscalXmlSyncControlRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessTestSupport;
import br.com.cshub.taxify.support.InMemoryCaptureCounts;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * N2-RN-11: the sentinel of a firm out of the parallel only counts (never downloads) both sides of the current month
 * and, up to day 10, the previous one - each side and month at most once every 24 h; a failure never stops it.
 */
class FiscalXmlSyncSchedulerSentinelTest {

    private final InMemoryCaptureCounts counts = new InMemoryCaptureCounts();
    private final FiscalXmlProvider provider = mock(FiscalXmlProvider.class);
    private final FiscalXmlSyncScheduler scheduler = new FiscalXmlSyncScheduler(mock(CompanyRepository.class),
            mock(FiscalXmlSyncControlRepository.class), mock(SubscriptionRepository.class), Map.of("sieg", provider),
            new FiscalXmlSyncProperties(), FirmAccessTestSupport.allowAll(), counts.service());

    private FiscalXmlSyncControl control() {
        Company company = new Company(UUID.randomUUID());
        company.setAccountingFirm(new AccountingFirm(UUID.randomUUID()));
        FiscalXmlSyncControl control = new FiscalXmlSyncControl();
        control.setCompany(company);
        return control;
    }

    @Test
    void upToDayTenBothMonthsAndBothSidesAreCountedButTheFreshOnesAreSkipped() {
        FiscalXmlSyncControl control = control();
        Company company = control.getCompany();
        LocalDate today = LocalDate.of(2026, 12, 5);
        LocalDateTime now = LocalDateTime.now(ZoneId.of("America/Recife"));
        counts.seed(company, CaptureSide.RECEIVED, YearMonth.of(2026, 12), 10, 10, now.minusHours(2)); // fresh: skipped
        counts.seed(company, CaptureSide.ISSUED, YearMonth.of(2026, 12), 10, 10, now.minusHours(30));  // old: counted
        when(provider.countShortfall(any(), any(), any(), any())).thenReturn(Optional.of(0));

        scheduler.sentinelCount(provider, control, today);

        verify(provider, never()).countShortfall(company.getId(), FiscalXmlSide.RECEIVED, LocalDate.of(2026, 12, 1), today);
        verify(provider).countShortfall(company.getId(), FiscalXmlSide.ISSUED, LocalDate.of(2026, 12, 1), today);
        verify(provider).countShortfall(company.getId(), FiscalXmlSide.RECEIVED, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        verify(provider).countShortfall(company.getId(), FiscalXmlSide.ISSUED, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        verify(provider, never()).recoverPage(any(), any(), any(), any(), any(Integer.class));
        verify(provider, never()).checkPreviousMonth(any(), any(), any(), any());
    }

    @Test
    void afterDayTenOnlyTheCurrentMonthAndAFailureNeverStopsTheOtherSide() {
        FiscalXmlSyncControl control = control();
        LocalDate today = LocalDate.of(2026, 12, 11);
        when(provider.countShortfall(any(), any(), any(), any())).thenThrow(new IllegalStateException("SIEG fora"));

        scheduler.sentinelCount(provider, control, today);

        verify(provider, times(2)).countShortfall(any(), any(), any(), any());
        verify(provider).countShortfall(control.getCompany().getId(), FiscalXmlSide.RECEIVED, LocalDate.of(2026, 12, 1), today);
        verify(provider).countShortfall(control.getCompany().getId(), FiscalXmlSide.ISSUED, LocalDate.of(2026, 12, 1), today);
    }
}
