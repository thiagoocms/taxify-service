package br.com.cshub.taxify.service;

import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.domain.capture.cte.CteRunCounters;
import br.com.cshub.taxify.domain.capture.cte.CteTickOrder;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.document.Document;
import br.com.cshub.taxify.domain.plan.Plan;
import br.com.cshub.taxify.domain.subscription.Subscription;
import br.com.cshub.taxify.enumerated.DocumentTypeEnum;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CompanyCertificateRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.SefazCteDistControlRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessTestSupport;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.CurrentPlanStubs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B-CTD-04: who the CT-e round serves (the NF-e's rule, CTD-RN-01), in which order and until which budget (CTD-RN-16,
 * CT-03, CT-21), the switch (CA-CTD-03) and the blocked firm (CA-CTD-10). Fictitious companies.
 */
class SefazCteDistSchedulerTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 29, 10, 45);

    private final AccountingFirm firm = new AccountingFirm(UUID.randomUUID());
    private final CompanyCertificateRepository certificates = mock(CompanyCertificateRepository.class);
    private final CompanyRepository companyRepository = mock(CompanyRepository.class);
    private final SubscriptionRepository subscriptions = mock(SubscriptionRepository.class);
    private final SefazCteDistService service = mock(SefazCteDistService.class);
    private final SefazCteDistControlRepository controls = mock(SefazCteDistControlRepository.class);
    private final SefazCteProperties properties = new SefazCteProperties();
    private final MutableClock clock = new MutableClock(NOW);
    private Company headOffice;
    private Company branch;

    @BeforeEach
    void setUp() {
        headOffice = company("11222333000181");
        branch = company("11222333000262");
        CompanyCertificate certificate = new CompanyCertificate();
        certificate.setCompany(headOffice);
        when(certificates.findAllWithCompany()).thenReturn(List.of(certificate));
        when(companyRepository.findByAccountingFirm_IdInAndDeletedIsFalseOrderByNameAsc(any())).thenReturn(List.of(headOffice, branch));
        CurrentPlanStubs.fromPerCompanyStubs(subscriptions, headOffice.getId(), branch.getId());
        plan(headOffice);
        plan(branch);
        when(service.capture(any(), anyInt())).thenReturn(new SefazCteDistService.Outcome(SefazCteDistService.Result.RAN,
                SefazCteDistControl.Status.OK, CteRunCounters.NONE, null));
    }

    private SefazCteDistScheduler scheduler(boolean blocked) {
        return new SefazCteDistScheduler(certificates, companyRepository, subscriptions, new SefazProperties(),
                blocked ? FirmAccessTestSupport.blocking(Set.of(firm.getId())) : FirmAccessTestSupport.allowAll(), service, controls,
                properties, clock);
    }

    private Company company(String cnpj) {
        Company company = new Company(UUID.randomUUID());
        company.setDocument(new Document(cnpj, DocumentTypeEnum.CNPJ));
        company.setUf("PE");
        company.setAccountingFirm(firm);
        return company;
    }

    private void plan(Company company) {
        Plan plan = new Plan(UUID.randomUUID());
        plan.setServices(Set.of(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION));
        Subscription subscription = new Subscription(UUID.randomUUID());
        subscription.setPlan(plan);
        when(subscriptions.findFirstByCompanyIdAndDeletedIsFalseAndStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDateDesc(
                eq(company.getId()), any(), any())).thenReturn(Optional.of(subscription));
    }

    private static SefazCteDistControl control(UUID company, Instant nextQueryAt, Instant lastRunAt) {
        return new SefazCteDistControl("id", company, CteNsu.ZERO, null, nextQueryAt, null, null, lastRunAt, null, null, null, null,
                null, null, null, false);
    }

    @Test
    void theBranchWithoutCertificateGoesWithTheHeadOfficeOne() {
        // CA-CTD-01 / 02: both served, each with its own CNPJ (the service asks with the company's own)
        scheduler(false).captureAll();

        verify(service).capture(headOffice, 20);
        verify(service).capture(branch, 20);
    }

    @Test
    void offOrBlockedAsksNothing() {
        // CA-CTD-10
        scheduler(true).captureAll();
        // CA-CTD-03
        properties.setEnabled(false);
        scheduler(false).captureAll();
        scheduler(false).tick();

        verify(service, never()).capture(any(), anyInt());
    }

    @Test
    void aCompanyStillWaitingIsSkipped() {
        // CT-03: up to date at 10:46:10 -> 11:51:10; the 11:45 round skips it
        clock.set(LocalDateTime.of(2026, 11, 29, 11, 45));
        Instant next = LocalDateTime.of(2026, 11, 29, 11, 51, 10).atZone(ZoneId.of("America/Recife")).toInstant();
        when(controls.findByCompanies(any())).thenReturn(List.of(control(headOffice.getId(), next, null)));

        scheduler(false).captureAll();

        verify(service, never()).capture(eq(headOffice), anyInt());
        verify(service).capture(branch, 20);
    }

    @Test
    void theBudgetLeavesTheRestForTheNextRound() {
        // CT-21 in small: the first company takes 55 min of the 50 min budget - the second one waits for the next round
        LocalDateTime[] current = {NOW};
        when(service.capture(any(), anyInt())).thenAnswer(invocation -> {
            current[0] = current[0].plusMinutes(55);
            clock.set(current[0]);
            return new SefazCteDistService.Outcome(SefazCteDistService.Result.RAN, SefazCteDistControl.Status.OK,
                    CteRunCounters.NONE, null);
        });

        scheduler(false).captureAll();

        verify(service, times(1)).capture(any(), anyInt());
    }

    @Test
    void theOldestWaitGoesFirstAndTheLeftoversKeepTheirPlace() {
        // CT-21: 600 due companies; 480 served (their next query = end of their run), 120 left; the 120 go first next time
        Instant start = Instant.parse("2026-11-29T13:45:00Z");
        List<UUID> eligible = new ArrayList<>();
        Map<UUID, SefazCteDistControl> rows = new HashMap<>();
        for (int i = 0; i < 600; i++) {
            UUID id = UUID.randomUUID();
            eligible.add(id);
            rows.put(id, control(id, start.minus(Duration.ofMinutes(600 - i)), start.minus(Duration.ofHours(1))));
        }
        List<UUID> first = CteTickOrder.of(eligible, rows, start).due();
        assertThat(first).hasSize(600).isEqualTo(eligible);
        Instant end = start.plus(Duration.ofMinutes(50));
        for (int i = 0; i < 480; i++) {
            UUID served = first.get(i);
            rows.put(served, control(served, start.plus(Duration.ofSeconds(6L * i)), start.plus(Duration.ofSeconds(6L * i))));
        }

        CteTickOrder.Plan next = CteTickOrder.of(eligible, rows, end.plus(Duration.ofMinutes(10)));

        assertThat(next.due().subList(0, 120)).containsExactlyElementsOf(first.subList(480, 600));
        assertThat(next.waiting()).isZero();
    }

    @Test
    void neverReadFirstThenTheOldestWait() {
        Instant now = Instant.parse("2026-11-29T13:45:00Z");
        UUID never = UUID.randomUUID();
        UUID old = UUID.randomUUID();
        UUID recent = UUID.randomUUID();
        UUID waiting = UUID.randomUUID();
        Map<UUID, SefazCteDistControl> rows = Map.of(
                old, control(old, now.minus(Duration.ofHours(3)), now.minus(Duration.ofHours(4))),
                recent, control(recent, now.minus(Duration.ofMinutes(5)), now.minus(Duration.ofHours(1))),
                waiting, control(waiting, now.plus(Duration.ofMinutes(5)), now.minus(Duration.ofHours(1))));

        CteTickOrder.Plan plan = CteTickOrder.of(List.of(recent, waiting, old, never), rows, now);

        assertThat(plan.due()).containsExactly(never, old, recent);
        assertThat(plan.waiting()).isEqualTo(1);
    }
}
