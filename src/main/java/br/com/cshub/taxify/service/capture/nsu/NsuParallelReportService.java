package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.capture.nsu.ParallelCheck;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository.CheckRow;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The parallel report (spec section 6.1): the exit criterion of a firm today and its days, newest first - for the
 * platform (any firm, 404 when it does not exist) and for the firm's ADMIN (their own firm). Counts only. Also the
 * platform's request of a run ({@code parallel-check/run}), queued for the minute routine.
 */
@Service
public class NsuParallelReportService {

    static final int DEFAULT_DAYS = 60;
    static final int MAX_DAYS = 120;

    private final NsuParallelCheckRepository checkRepository;
    private final NsuParallelReadinessService readinessService;
    private final NsuModeService modeService;
    private final AccountingFirmRepository firmRepository;
    private final TenantAccessService tenantAccess;
    private final MessageService messageService;
    private final Clock clock;

    public NsuParallelReportService(NsuParallelCheckRepository checkRepository, NsuParallelReadinessService readinessService,
                                    NsuModeService modeService, AccountingFirmRepository firmRepository,
                                    TenantAccessService tenantAccess, MessageService messageService, Clock clock) {
        this.checkRepository = checkRepository;
        this.readinessService = readinessService;
        this.modeService = modeService;
        this.firmRepository = firmRepository;
        this.tenantAccess = tenantAccess;
        this.messageService = messageService;
        this.clock = clock;
    }

    public NsuDTOs.ParallelReport platformReport(UUID firmId, Integer days) {
        int window = days(days);
        checkFirmExists(firmId);
        return report(firmId, window);
    }

    /** The current user's firm (ADMIN only, by the route's rule). */
    public NsuDTOs.ParallelReport firmReport(Integer days) {
        int window = days(days);
        UUID firmId = tenantAccess.getCurrentAccountingFirmId().orElseThrow(() -> new ResourceNotFoundException(
                "error.generic.not.found", messageService.getMessage("error.generic.not.found")));
        return report(firmId, window);
    }

    /** N2-RN-09: the platform asks for the firm's run of today; the minute routine does it (never in the request). */
    public NsuDTOs.ParallelCheckQueued queueRun(UUID firmId, String actor) {
        checkFirmExists(firmId);
        checkRepository.queue(firmId, LocalDate.now(clock), actor, LocalDateTime.now(clock));
        return new NsuDTOs.ParallelCheckQueued(true);
    }

    private NsuDTOs.ParallelReport report(UUID firmId, int window) {
        LocalDate today = LocalDate.now(clock);
        Optional<Row> row = modeService.row(firmId);
        LocalDate since = NsuParallelReadinessService.streakSince(row.orElse(null));
        LocalDate shownFrom = today.minusDays(window - 1L);
        LocalDate readFrom = since == null || since.isAfter(shownFrom) ? shownFrom : since;
        List<CheckRow> rows = checkRepository.findSince(firmId, readFrom);
        NsuModeService.Mode mode = row.map(modeService::modeOf).orElse(NsuModeService.Mode.PERIOD);
        NsuParallelReadinessService.Readiness readiness = readinessService.readinessOf(firmId, rows, since);
        boolean inParallel = mode == NsuModeService.Mode.PARALLEL;
        List<NsuDTOs.ParallelDay> days = rows.stream()
                .filter(day -> !day.checkDate().isBefore(shownFrom))
                .filter(day -> ParallelCheck.Result.valueOf(day.result()).evaluated())
                .map(NsuParallelReportService::day).toList();
        return new NsuDTOs.ParallelReport(firmId, mode.name(), row.map(Row::parallelUntil).orElse(null),
                row.map(modeService::overdue).orElse(false), inParallel && readiness.ready(), readiness.streakDays(),
                readiness.requiredDays(), readiness.crossesMonthTurn(), days);
    }

    private static NsuDTOs.ParallelDay day(CheckRow row) {
        NsuDTOs.ParallelChecks checks = new NsuDTOs.ParallelChecks(row.onlyPeriod(),
                new NsuDTOs.ByType(row.onlyPeriodNfe(), row.onlyPeriodNfce(), row.onlyPeriodNfse()), row.countShortfall(),
                new NsuDTOs.ByType(row.countShortfallNfe(), row.countShortfallNfce(), null), row.countsMissing(),
                row.cteCountDiff(), row.periodEventsFound(), row.streamHealthy(), row.upToDateRatio(), row.pendingReadFailures());
        List<String> failing = row.failingChecks() == null || row.failingChecks().isBlank() ? List.of()
                : Arrays.asList(row.failingChecks().split(","));
        return new NsuDTOs.ParallelDay(row.checkDate(), row.result(), checks, failing);
    }

    private int days(Integer days) {
        int value = days == null ? DEFAULT_DAYS : days;
        if (value < 1 || value > MAX_DAYS) {
            throw new BadRequestException("error.capture.filter.invalid", messageService.getMessage("error.capture.filter.invalid"),
                    Map.of("invalidField", "days"));
        }
        return value;
    }

    private void checkFirmExists(UUID firmId) {
        if (firmId == null || !firmRepository.existsById(firmId)) {
            throw new ResourceNotFoundException("error.generic.not.found", messageService.getMessage("error.generic.not.found"));
        }
    }
}
