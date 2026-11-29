package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.enumerated.ParallelExitKind;
import br.com.cshub.taxify.enumerated.ParallelExitReason;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * N2-RN-01 and 02 without a database: the mode decided by the approval and never by the date (CT-N2-01), {@code overdue},
 * the firms whose period capture the NSU replaces, the body of the exit (CT-N2-05) and the required days (30 for the
 * platform firm, the variable for the others).
 */
class NsuParallelExitRulesTest {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    /** 29/12/2026 10:00 in Recife. */
    private static final Clock DEC_29 = Clock.fixed(Instant.parse("2026-12-29T13:00:00Z"), RECIFE);
    private static final UUID F1 = UUID.fromString("00000000-0000-0000-0000-0000000000f1");

    private final FirmCaptureProviderRepository repository = mock(FirmCaptureProviderRepository.class);
    private final SiegNsuProperties properties = new SiegNsuProperties();

    private NsuModeService modeService(Clock clock) {
        properties.setEnabled(true);
        CursorCaptureProvider provider = mock(CursorCaptureProvider.class);
        when(provider.providerKey()).thenReturn("SIEG");
        return new NsuModeService(repository, properties, provider, clock);
    }

    private static Row row(LocalDate parallelUntil, Instant approvedAt) {
        return new Row("r1", F1, "SIEG", "NSU", true, LocalDate.of(2026, 11, 28), parallelUntil, approvedAt,
                approvedAt == null ? null : "tony", approvedAt == null ? null : "OVERRIDE", null, null);
    }

    @Test
    void ctN201APastTargetDateWithoutApprovalStaysInTheParallelAndIsOverdue() {
        NsuModeService service = modeService(DEC_29);
        Row f1 = row(LocalDate.of(2026, 12, 28), null);
        assertThat(service.modeOf(f1)).isEqualTo(NsuModeService.Mode.PARALLEL);
        assertThat(service.overdue(f1)).isTrue();

        when(repository.findEnabled("SIEG", "NSU")).thenReturn(List.of(f1));
        assertThat(service.firmsReplacingPeriod()).as("the period mode keeps the daily capture of F1").isEmpty();
    }

    @Test
    void theTargetDateItselfIsNotOverdue() {
        NsuModeService service = modeService(DEC_29);
        assertThat(service.overdue(row(LocalDate.of(2026, 12, 29), null))).isFalse();
        assertThat(service.overdue(row(null, null))).as("no target date").isFalse();
    }

    @Test
    void onlyTheApprovalTurnsTheModeIntoNsu() {
        NsuModeService service = modeService(DEC_29);
        Row approvedBeforeTheTarget = row(LocalDate.of(2027, 3, 31), Instant.parse("2026-12-20T12:00:00Z"));
        assertThat(service.modeOf(approvedBeforeTheTarget)).isEqualTo(NsuModeService.Mode.NSU);
        assertThat(service.overdue(approvedBeforeTheTarget)).isFalse();

        when(repository.findEnabled("SIEG", "NSU")).thenReturn(List.of(approvedBeforeTheTarget));
        assertThat(service.firmsReplacingPeriod()).containsExactly(F1);
    }

    @Test
    void offRowsAndTheEnvironmentOffArePeriodWhateverTheApproval() {
        NsuModeService service = modeService(DEC_29);
        Row off = new Row("r1", F1, "SIEG", "PERIOD", false, null, null, Instant.parse("2026-12-20T12:00:00Z"), "tony",
                "DIRECT", null, null);
        assertThat(service.modeOf(off)).isEqualTo(NsuModeService.Mode.PERIOD);
        assertThat(service.overdue(off)).isFalse();
        properties.setEnabled(false);
        assertThat(service.modeOf(row(LocalDate.of(2026, 12, 28), null))).isEqualTo(NsuModeService.Mode.PERIOD);
    }

    // ------------------------------------------------------------------ body of the exit (N2-RN-02)

    private NsuParallelExitService exitService() {
        MessageService messages = mock(MessageService.class);
        when(messages.getMessage(anyString())).thenReturn("msg");
        return new NsuParallelExitService(modeService(DEC_29), readiness(false), messages, JsonMapper.builder().build());
    }

    private NsuParallelReadinessService readiness(boolean platformFirm) {
        PlatformAdminService platform = mock(PlatformAdminService.class);
        when(platform.isPlatformFirm(F1)).thenReturn(platformFirm);
        NsuParallelCheckRepository checks = mock(NsuParallelCheckRepository.class);
        when(checks.findSince(any(), any())).thenReturn(List.of());
        return new NsuParallelReadinessService(properties, platform, checks, DEC_29);
    }

    private static void assertInvalid(Runnable call, String field) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(BadRequestException.class, error -> {
            assertThat(error.getCode()).isEqualTo("error.capture.filter.invalid");
            assertThat(error.getExtras()).containsEntry("invalidField", field);
        });
    }

    @Test
    void ctN205FreeTextAsTheReasonIsRefused() {
        NsuParallelExitService service = exitService();
        assertInvalid(() -> service.parse(new NsuDTOs.ParallelExitRequest("OVERRIDE", "nota 123 do cliente X")), "reason");
    }

    @Test
    void overrideNeedsAReasonOfTheListAndTheKindIsChecked() {
        NsuParallelExitService service = exitService();
        assertInvalid(() -> service.parse(new NsuDTOs.ParallelExitRequest("OVERRIDE", null)), "reason");
        assertInvalid(() -> service.parse(new NsuDTOs.ParallelExitRequest("OVERRIDE", " ")), "reason");
        assertInvalid(() -> service.parse(new NsuDTOs.ParallelExitRequest("DIRECT", null)), "kind");
        assertInvalid(() -> service.parse(new NsuDTOs.ParallelExitRequest(null, null)), "kind");
        assertInvalid(() -> service.parse(new NsuDTOs.ParallelExitRequest("LATER", null)), "kind");
        assertInvalid(() -> service.parse(null), "kind");

        assertThat(service.parse(new NsuDTOs.ParallelExitRequest("OVERRIDE", "EXPLAINED_NEW_COMPANY")))
                .isEqualTo(new NsuParallelExitService.Command(ParallelExitKind.OVERRIDE, ParallelExitReason.EXPLAINED_NEW_COMPANY));
        assertThat(service.parse(new NsuDTOs.ParallelExitRequest("CRITERIA_MET", null)))
                .isEqualTo(new NsuParallelExitService.Command(ParallelExitKind.CRITERIA_MET, null));
        assertInvalid(() -> service.parse(new NsuDTOs.ParallelExitRequest("CRITERIA_MET", "whatever")), "reason");
    }

    @Test
    void thePlatformFirmNeeds30DaysAndTheOthersTheVariable() {
        properties.setExitRequiredDays(15);
        assertThat(readiness(true).requiredDays(F1)).isEqualTo(30);
        assertThat(readiness(false).requiredDays(F1)).isEqualTo(15);
        assertThat(readiness(false).readinessOf(F1, row(null, null)).ready()).isFalse();
    }
}
