package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.capture.CapturePriorityRequest;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.capture.CapturePriorityResponseDTO;
import br.com.cshub.taxify.dto.capture.SyncNowSourceDTO;
import br.com.cshub.taxify.enumerated.SyncNowNotApplicableReason;
import br.com.cshub.taxify.enumerated.SyncNowSource;
import br.com.cshub.taxify.enumerated.SyncNowSourceStatus;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.repository.CapturePriorityRequestRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** SNA-RN-07, 08, 11, 13: the SIEG decided as before and the other sources answered alongside (CA-SNA-05, 06, 07, 09). */
class CapturePrioritySyncNowAllSourcesTest {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");

    private final CapturePriorityRequestRepository repository = mock(CapturePriorityRequestRepository.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
    private final CapturePriorityProperties properties = new CapturePriorityProperties();
    private final FiscalXmlSyncProperties sync = new FiscalXmlSyncProperties();
    private final FirmAccessService firmAccess = mock(FirmAccessService.class, RETURNS_DEEP_STUBS);
    private final CaptureEntitlement entitlement = mock(CaptureEntitlement.class);
    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final MessageService messages = mock(MessageService.class);
    private final CapturePriorityWriter writer = mock(CapturePriorityWriter.class);
    private final SyncNowDispatcher dispatcher = mock(SyncNowDispatcher.class);
    private final CaptureSourceEligibility eligibility = mock(CaptureSourceEligibility.class);
    private final AccountingFirm firm = new AccountingFirm(UUID.randomUUID());
    private final Company alfa = new Company(UUID.randomUUID());
    private final User admin = new User(UUID.randomUUID());
    private final List<SyncNowSourceDTO> started = List.of(SyncNowSourceDTO.started(SyncNowSource.SEFAZ_NFE),
            SyncNowSourceDTO.started(SyncNowSource.SEFAZ_CTE), SyncNowSourceDTO.started(SyncNowSource.ADN));
    private CapturePriorityService service;

    @BeforeEach
    void setUp() {
        sync.setEnabled(true);
        properties.setAllSourcesEnabled(true);
        service = new CapturePriorityService(repository, companies, properties, sync, firmAccess, entitlement, currentUser,
                messages, Clock.fixed(LocalDateTime.of(2026, 12, 3, 10, 20).atZone(RECIFE).toInstant(), RECIFE), writer);
        service.setSyncNowAllSources(dispatcher, eligibility);
        alfa.setAccountingFirm(firm);
        admin.setAccountingFirm(firm);
        when(currentUser.getCurrentUser()).thenReturn(Optional.of(admin));
        when(companies.findById(alfa.getId())).thenReturn(Optional.of(alfa));
        when(firmAccess.accessOf(firm.getId()).allowsAutomaticRoutines()).thenReturn(true);
        when(messages.getMessage(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(eligibility.sieg(alfa)).thenReturn(Optional.empty());
        when(dispatcher.dispatch(alfa)).thenReturn(started);
        when(repository.findOpenOrdered()).thenReturn(List.of());
    }

    private CapturePriorityRequest queued() {
        CapturePriorityRequest request = new CapturePriorityRequest(alfa.getId(), firm.getId(), admin.getId(), "FIRM",
                LocalDateTime.of(2026, 12, 3, 10, 20));
        when(writer.open(any(), any(), any(), any(), any(), any())).thenReturn(new CapturePriorityWriter.Opened(request, true));
        when(repository.findOpenOrdered()).thenReturn(List.of(request));
        return request;
    }

    @Test
    void allFourStartedKeepTheSiegFieldsOnTop() {
        // CA-SNA-01
        CapturePriorityRequest request = queued();

        CapturePriorityResponseDTO answer = service.request(alfa.getId(), false);

        assertThat(answer.requestId()).isEqualTo(request.getId());
        assertThat(answer.outcome()).isEqualTo("QUEUED");
        assertThat(answer.sources()).extracting(SyncNowSourceDTO::source)
                .containsExactly(SyncNowSource.SIEG, SyncNowSource.SEFAZ_NFE, SyncNowSource.SEFAZ_CTE, SyncNowSource.ADN);
        assertThat(answer.sources()).extracting(SyncNowSourceDTO::status).containsOnly(SyncNowSourceStatus.STARTED);
        assertThat(answer.completedInRequest()).isFalse();
    }

    @Test
    void theSiegCooldownDoesNotStopTheOthers() {
        // CA-SNA-05 / CT-SNA-11: cooldown until 00:30 of the next day
        OffsetDateTime retryAt = OffsetDateTime.parse("2026-12-04T00:30:00-03:00");
        when(writer.open(any(), any(), any(), any(), any(), any())).thenThrow(new TooManyRequestsException(
                "error.capture.priority.cooldown", "msg", Map.of("retryAt", retryAt)));

        CapturePriorityResponseDTO answer = service.request(alfa.getId(), false);

        SyncNowSourceDTO sieg = answer.sources().get(0);
        assertThat(sieg.status()).isEqualTo(SyncNowSourceStatus.WAITING);
        assertThat(sieg.code()).isEqualTo("error.capture.priority.cooldown");
        assertThat(sieg.retryAt()).isEqualTo(retryAt);
        assertThat(answer.requestId()).isNull();
        assertThat(answer.status()).isNull();
        assertThat(answer.outcome()).isNull();
        verify(dispatcher).dispatch(alfa);
    }

    @Test
    void theFirmsLimitsAreARefusedLine() {
        when(writer.open(any(), any(), any(), any(), any(), any())).thenThrow(new TooManyRequestsException(
                "error.capture.priority.firm.daily.limit", "msg", Map.of("limit", 10)));

        SyncNowSourceDTO sieg = service.request(alfa.getId(), true).sources().get(0);

        assertThat(sieg.status()).isEqualTo(SyncNowSourceStatus.REFUSED);
        assertThat(sieg.code()).isEqualTo("error.capture.priority.firm.daily.limit");
    }

    @Test
    void anOpenSiegRequestIsAlreadyRunning() {
        CapturePriorityRequest request = new CapturePriorityRequest(alfa.getId(), firm.getId(), admin.getId(), "FIRM",
                LocalDateTime.of(2026, 12, 3, 10, 0));
        when(writer.open(any(), any(), any(), any(), any(), any())).thenReturn(new CapturePriorityWriter.Opened(request, false));

        CapturePriorityResponseDTO answer = service.request(alfa.getId(), false);

        assertThat(answer.sources().get(0).status()).isEqualTo(SyncNowSourceStatus.ALREADY_RUNNING);
        assertThat(answer.requestId()).isEqualTo(request.getId());
    }

    @Test
    void siegOutOfThePlanIsNotApplicableWithTheCodeOfToday() {
        when(eligibility.sieg(alfa)).thenReturn(Optional.of(SyncNowNotApplicableReason.NOT_IN_PLAN));

        CapturePriorityResponseDTO answer = service.request(alfa.getId(), false);

        SyncNowSourceDTO sieg = answer.sources().get(0);
        assertThat(sieg.status()).isEqualTo(SyncNowSourceStatus.NOT_APPLICABLE);
        assertThat(sieg.notApplicableReason()).isEqualTo(SyncNowNotApplicableReason.NOT_IN_PLAN);
        assertThat(sieg.code()).isEqualTo("error.capture.priority.not.in.plan");
        verifyNoInteractions(writer);
    }

    @Test
    void nothingApplicableIs409WithTheSourcesOnTop() {
        // CA-SNA-06
        when(eligibility.sieg(alfa)).thenReturn(Optional.of(SyncNowNotApplicableReason.NOT_IN_PLAN));
        when(dispatcher.dispatch(alfa)).thenReturn(List.of(
                SyncNowSourceDTO.notApplicable(SyncNowSource.SEFAZ_NFE, SyncNowNotApplicableReason.NO_CERTIFICATE, null),
                SyncNowSourceDTO.notApplicable(SyncNowSource.SEFAZ_CTE, SyncNowNotApplicableReason.NO_CERTIFICATE, null),
                SyncNowSourceDTO.notApplicable(SyncNowSource.ADN, SyncNowNotApplicableReason.NOT_IN_PLAN, null)));

        assertThatThrownBy(() -> service.request(alfa.getId(), false))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("error.capture.syncnow.nothing.applicable");
                    assertThat((List<?>) e.getExtras().get("sources")).hasSize(4);
                });
    }

    @Test
    void anotherFirmsCompanyIs404AndNothingIsTouched() {
        // CA-SNA-07
        alfa.setAccountingFirm(new AccountingFirm(UUID.randomUUID()));

        assertThatThrownBy(() -> service.request(alfa.getId(), false)).isInstanceOf(ResourceNotFoundException.class);

        verifyNoInteractions(dispatcher, writer, eligibility);
    }

    @Test
    void withTheSwitchOffTheAnswerIsTheOneOfToday() {
        // CA-SNA-09 / CT-SNA-14
        properties.setAllSourcesEnabled(false);
        when(entitlement.siegEntitled(alfa.getId())).thenReturn(true);
        queued();

        CapturePriorityResponseDTO answer = service.request(alfa.getId(), false);

        assertThat(answer.sources()).isNull();
        assertThat(answer.outcome()).isEqualTo("QUEUED");
        verify(dispatcher, never()).dispatch(any());
        verifyNoInteractions(eligibility);
    }
}
