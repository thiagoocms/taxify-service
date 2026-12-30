package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.repository.NfseReportRow;
import br.com.cshub.taxify.repository.NfseRepository;
import br.com.cshub.taxify.service.report.NfseReportProperties;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** NR-RN-02, 13 and 14 without a database: the period rules, the ceiling before reading and the slots per instance. */
class NfseReportServiceTest {

    private static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 31);

    private final NfseRepository repository = mock(NfseRepository.class);
    private final CompanyValidation companyValidation = mock(CompanyValidation.class);
    private final MessageService messages = mock(MessageService.class);
    private final UUID companyId = UUID.randomUUID();
    private NfseReportProperties properties;

    @BeforeEach
    void setUp() {
        properties = new NfseReportProperties();
        Company company = mock(Company.class);
        when(company.getId()).thenReturn(companyId);
        when(company.getName()).thenReturn("Empresa Exemplo Servicos Ltda");
        when(companyValidation.checkExist(companyId)).thenReturn(company);
        when(messages.getMessage(any(String.class))).thenAnswer(call -> call.getArgument(0));
        when(messages.getMessage(any(String.class), any(String[].class))).thenAnswer(call -> call.getArgument(0));
    }

    private NfseReportService service() {
        return new NfseReportService(repository, companyValidation, messages, properties,
                Clock.system(ZoneId.of("America/Recife")), mock(PlatformTransactionManager.class));
    }

    @Test
    void ctNr10AndCaNr05MissingOrWrongPeriodsAre400() {
        NfseReportService service = service();

        assertThatThrownBy(() -> service.generate(companyId.toString(), null, TO)).isInstanceOfSatisfying(BadRequestException.class,
                e -> assertThat(e.getCode()).isEqualTo("error.nfse.report.period.required"));
        assertThatThrownBy(() -> service.generate(companyId.toString(), FROM, null)).isInstanceOfSatisfying(BadRequestException.class,
                e -> assertThat(e.getCode()).isEqualTo("error.nfse.report.period.required"));
        assertThatThrownBy(() -> service.generate(companyId.toString(), TO, FROM)).isInstanceOfSatisfying(BadRequestException.class,
                e -> assertThat(e.getCode()).isEqualTo("error.nfse.report.period.invalid"));
        assertThatThrownBy(() -> service.generate(companyId.toString(), LocalDate.of(2026, 1, 1), LocalDate.of(2027, 2, 6)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getCode()).isEqualTo("error.nfse.report.period.invalid"));
        assertThatThrownBy(() -> service.generate(companyId.toString(), LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 2)))
                .as("367 days").isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.generate("not-a-uuid", FROM, TO)).isInstanceOfSatisfying(BadRequestException.class,
                e -> assertThat(e.getCode()).isEqualTo("error.generic.bad.request"));
        verify(repository, never()).findForReport(any(), any(), any());
    }

    @Test
    void aWholeLeapYearIsAllowed() {
        when(repository.countForReport(any(), any(), any())).thenReturn(0L);
        when(repository.findForReport(any(), any(), any())).thenReturn(List.of());

        assertThat(service().generate(companyId.toString(), LocalDate.of(2028, 1, 1), LocalDate.of(2028, 12, 31)).fileName())
                .isEqualTo("relatorio-nfse-2028-01-01_2028-12-31.pdf");
    }

    @Test
    void caNr06TooManyNotesIs422WithCountAndMaxAndNothingIsRead() {
        properties.setMaxNotes(3);
        when(repository.countForReport(any(), any(), any())).thenReturn(4L);

        assertThatThrownBy(() -> service().generate(companyId.toString(), FROM, TO)).isInstanceOfSatisfying(UnprocessableEntityException.class,
                e -> {
                    assertThat(e.getCode()).isEqualTo("error.nfse.report.too.large");
                    assertThat(e.getExtras()).containsEntry("count", 4L).containsEntry("max", 3);
                });
        verify(repository, never()).findForReport(any(), any(), any());
    }

    @Test
    void ctNr09ThreeAtTheSameTimeWithTheCeilingOfTwoGiveTwoReportsAndOne429() throws Exception {
        properties.setMaxConcurrent(2);
        CountDownLatch inside = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        when(repository.countForReport(any(), any(), any())).thenReturn(0L);
        when(repository.findForReport(any(), any(), any())).thenAnswer(call -> {
            reads.incrementAndGet();
            inside.countDown();
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
            return List.<NfseReportRow>of();
        });
        NfseReportService service = service();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            List<Future<?>> running = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                running.add(pool.submit(() -> service.generate(companyId.toString(), FROM, TO)));
            }
            assertThat(inside.await(20, TimeUnit.SECONDS)).as("two generations in progress").isTrue();
            assertThat(service.slotsInUse()).isEqualTo(2);

            assertThatThrownBy(() -> service.generate(companyId.toString(), FROM, TO)).isInstanceOfSatisfying(TooManyRequestsException.class,
                    e -> assertThat(e.getCode()).isEqualTo("error.nfse.report.busy"));

            release.countDown();
            for (Future<?> generation : running) {
                generation.get(20, TimeUnit.SECONDS); // the two in progress finish normally
            }
            assertThat(reads.get()).isEqualTo(2);
            assertThat(service.slotsInUse()).isZero(); // the slots came back
            assertThat(service.generate(companyId.toString(), FROM, TO).content()).isNotEmpty();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aFailureGivesTheSlotBack() {
        properties.setMaxConcurrent(1);
        when(repository.countForReport(any(), any(), any())).thenThrow(new IllegalStateException("db down"));
        NfseReportService service = service();

        assertThatThrownBy(() -> service.generate(companyId.toString(), FROM, TO)).isInstanceOf(IllegalStateException.class);
        assertThat(service.slotsInUse()).isZero();
    }

    @Test
    void zeroConcurrentIsTheEmergencySwitch() {
        properties.setMaxConcurrent(0);

        assertThatThrownBy(() -> service().generate(companyId.toString(), FROM, TO)).isInstanceOf(TooManyRequestsException.class);
    }
}
