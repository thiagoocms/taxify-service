package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.capture.nsu.ParallelCheck;
import br.com.cshub.taxify.domain.capture.nsu.ParallelStreak;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository.CheckRow;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Whether a firm's parallel may end by the criterion (N2-RN-08): {@code streakDays} days in a row passed, at least
 * {@code requiredDays} (30 for the platform firm - the CS Hub, NSU-RN-14 - and {@code TAXIFY_SIEG_NSU_EXIT_REQUIRED_DAYS}
 * for the others) and crossing a month turn (P-N2-11). The streak counts only the days since the NSU was turned on or
 * since the last return to the parallel ({@code parallel_streak_from}, N2-RN-03). One query per firm.
 */
@Service
public class NsuParallelReadinessService {

    static final int PLATFORM_FIRM_REQUIRED_DAYS = 30;

    /** The criterion of a firm today. {@code failingChecks}: the checks of the last evaluated day that failed ({@code C1}...). */
    public record Readiness(boolean ready, int streakDays, int requiredDays, boolean crossesMonthTurn,
                            List<String> failingChecks) {
    }

    private final SiegNsuProperties properties;
    private final PlatformAdminService platformAdminService;
    private final NsuParallelCheckRepository checkRepository;
    private final Clock clock;

    public NsuParallelReadinessService(SiegNsuProperties properties, PlatformAdminService platformAdminService,
                                       NsuParallelCheckRepository checkRepository, Clock clock) {
        this.properties = properties;
        this.platformAdminService = platformAdminService;
        this.checkRepository = checkRepository;
        this.clock = clock;
    }

    public int requiredDays(UUID firmId) {
        return platformAdminService.isPlatformFirm(firmId) ? PLATFORM_FIRM_REQUIRED_DAYS : properties.getExitRequiredDays();
    }

    /** The first day that counts for the streak of the row (null = the whole history). */
    public static LocalDate streakSince(Row row) {
        if (row == null) {
            return null;
        }
        if (row.streakFrom() != null && (row.validFrom() == null || row.streakFrom().isAfter(row.validFrom()))) {
            return row.streakFrom();
        }
        return row.validFrom();
    }

    public Readiness readinessOf(UUID firmId, Row row) {
        LocalDate since = streakSince(row);
        LocalDate from = since == null ? LocalDate.now(clock).minusDays(400) : since;
        return readinessOf(firmId, checkRepository.findSince(firmId, from), since);
    }

    /**
     * The criterion of many firms at once, their days read in one query from the earliest start among them (each firm
     * then counts only from its own start) - the platform's list per firm.
     */
    public Map<UUID, Readiness> readinessOf(Map<UUID, Row> rows) {
        Map<UUID, Readiness> result = new HashMap<>();
        if (rows.isEmpty()) {
            return result;
        }
        LocalDate fallback = LocalDate.now(clock).minusDays(400);
        LocalDate from = rows.values().stream().map(row -> {
            LocalDate since = streakSince(row);
            return since == null ? fallback : since;
        }).min(LocalDate::compareTo).orElse(fallback);
        Map<UUID, List<CheckRow>> byFirm = new HashMap<>();
        for (CheckRow day : checkRepository.findSinceOfFirms(rows.keySet(), from)) {
            byFirm.computeIfAbsent(day.firmId(), key -> new ArrayList<>()).add(day);
        }
        rows.forEach((firmId, row) -> {
            LocalDate since = streakSince(row);
            List<CheckRow> days = byFirm.getOrDefault(firmId, List.of()).stream()
                    .filter(day -> !day.checkDate().isBefore(since == null ? fallback : since)).toList();
            result.put(firmId, readinessOf(firmId, days, since));
        });
        return result;
    }

    /** The criterion over days already read (the report reads them once for both). */
    public Readiness readinessOf(UUID firmId, List<CheckRow> days, LocalDate since) {
        int required = requiredDays(firmId);
        ParallelStreak streak = ParallelStreak.of(days.stream()
                .map(day -> new ParallelStreak.Day(day.checkDate(), ParallelCheck.Result.valueOf(day.result()))).toList(), since);
        List<String> failing = days.stream()
                .filter(day -> ParallelCheck.Result.valueOf(day.result()).evaluated())
                .filter(day -> since == null || !day.checkDate().isBefore(since))
                .max((a, b) -> a.checkDate().compareTo(b.checkDate()))
                .map(day -> day.failingChecks() == null || day.failingChecks().isBlank() ? List.<String>of()
                        : Arrays.asList(day.failingChecks().split(",")))
                .orElse(List.of());
        return new Readiness(streak.ready(required), streak.days(), required, streak.crossesMonthTurn(), List.copyOf(failing));
    }
}
