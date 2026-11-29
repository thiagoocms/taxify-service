package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.capture.nsu.NsuFirstLoadEstimate;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.enumerated.NsuHealthLevel;
import br.com.cshub.taxify.enumerated.NsuHealthReason;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository.Stream;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository.DayStats;
import br.com.cshub.taxify.service.capture.nsu.NsuHealthService.FirmHealth;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The platform console's health of the NSU stream of each firm (N2-RN-39, P-N2-02): filtered, ordered and paged in memory
 * over the few firms with the NSU on, from the numbers {@link NsuHealthService} reads in a fixed number of queries.
 * The name of the firm only - never a company, a client's CNPJ, an access key or the SIEG key.
 */
@Service
public class NsuFirmHealthQueryService {

    static final int MAX_SIZE = 200;
    private static final Set<String> MODES = Set.of(NsuModeService.Mode.PARALLEL.name(), NsuModeService.Mode.NSU.name());

    private final NsuHealthService healthService;
    private final NsuParallelReadinessService readinessService;
    private final AccountingFirmRepository firmRepository;
    private final MessageService messageService;
    private final Clock clock;

    public NsuFirmHealthQueryService(NsuHealthService healthService, NsuParallelReadinessService readinessService,
                                     AccountingFirmRepository firmRepository, MessageService messageService, Clock clock) {
        this.healthService = healthService;
        this.readinessService = readinessService;
        this.firmRepository = firmRepository;
        this.messageService = messageService;
        this.clock = clock;
    }

    /**
     * @param healthFilter the levels to keep (null/empty = all); @param mode PARALLEL or NSU (null = both);
     *                     @param sort {@code health} (default {@code health,desc}: the worst first), {@code lagNsu} or
     *                     {@code firmName}, with {@code ,asc|,desc}; ties by name, then id. 400 on a bad parameter.
     */
    @Transactional(readOnly = true)
    public Page<NsuDTOs.FirmHealthView> page(List<String> healthFilter, String mode, int page, int size, String sort) {
        Set<NsuHealthLevel> levels = levels(healthFilter);
        if (mode != null && !MODES.contains(mode)) {
            throw invalid("mode");
        }
        if (page < 0) {
            throw invalid("page");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw invalid("size");
        }
        Map<UUID, FirmHealth> all = healthService.evaluateAll();
        Map<UUID, String> names = new HashMap<>();
        for (AccountingFirm firm : firmRepository.findAllById(all.keySet())) {
            names.put(firm.getId(), firm.getName());
        }
        Comparator<FirmHealth> order = order(sort, names);
        List<FirmHealth> kept = new ArrayList<>(all.values().stream()
                .filter(item -> levels.isEmpty() || levels.contains(item.health().level()))
                .filter(item -> mode == null || item.mode().name().equals(mode)).toList());
        kept.sort(order.thenComparing(item -> names.getOrDefault(item.firmId(), ""), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(item -> item.firmId().toString()));
        int from = (int) Math.min(kept.size(), (long) page * size);
        int to = (int) Math.min(kept.size(), (long) from + size);
        List<FirmHealth> shown = kept.subList(from, to);
        // the criterion of the firms of the page in the parallel, one query for all of them
        Map<UUID, FirmCaptureProviderRepository.Row> inParallel = new HashMap<>();
        shown.stream().filter(item -> item.mode() == NsuModeService.Mode.PARALLEL)
                .forEach(item -> inParallel.put(item.firmId(), item.row()));
        Map<UUID, NsuParallelReadinessService.Readiness> readiness = readinessService.readinessOf(inParallel);
        List<NsuDTOs.FirmHealthView> views = shown.stream()
                .map(item -> view(item, names.get(item.firmId()), readiness.get(item.firmId()))).toList();
        return new PageImpl<>(views, PageRequest.of(page, size), kept.size());
    }

    private NsuDTOs.FirmHealthView view(FirmHealth item, String firmName, NsuParallelReadinessService.Readiness readiness) {
        Stream stream = item.stream();
        Long lag = lag(stream);
        DayStats today = item.today();
        NsuDTOs.ParallelSummary parallel = null;
        if (item.mode() == NsuModeService.Mode.PARALLEL && readiness != null) {
            parallel = new NsuDTOs.ParallelSummary(readiness.streakDays(), readiness.requiredDays(), readiness.ready(), item.overdue());
        }
        return new NsuDTOs.FirmHealthView(item.firmId(), firmName, item.mode().name(), item.health().level().name(),
                item.health().reasons().stream().map(NsuHealthReason::name).toList(), lag, offset(item.lastUpToDateAt()),
                stream == null ? null : offset(stream.lastSuccessAt()), stream == null ? 0 : stream.consecutiveFailures(),
                stream == null ? null : stream.failureCode(), stream == null ? null : stream.warningCode(), firstLoad(stream, lag),
                new NsuDTOs.FirmToday(today.requests(), today.fetched(), today.storedNew(), today.unmatched(), today.parseErrors(),
                        today.skippedNsu(), today.discardedTooOld()), item.readFailuresOpen(), parallel);
    }

    private NsuDTOs.FirstLoad firstLoad(Stream stream, Long lag) {
        if (stream == null || stream.firstLoadDoneAt() != null || lag == null) {
            return null;
        }
        return new NsuDTOs.FirstLoad(lag, offset(NsuFirstLoadEstimate.estimatedEnd(clock.instant(), lag, stream.lastCycleNsus(),
                stream.lastCycleMs())));
    }

    private static Long lag(Stream stream) {
        return stream == null || stream.cursor() == null || stream.providerLast() == null ? null
                : Math.max(0, stream.providerLast() - stream.cursor());
    }

    private Comparator<FirmHealth> order(String sort, Map<UUID, String> names) {
        String value = sort == null || sort.isBlank() ? "health,desc" : sort.strip();
        String[] parts = value.split(",");
        if (parts.length > 2) {
            throw invalid("sort");
        }
        String direction = parts.length == 2 ? parts[1].strip().toLowerCase(Locale.ROOT) : null;
        if (direction != null && !direction.equals("asc") && !direction.equals("desc")) {
            throw invalid("sort");
        }
        switch (parts[0].strip()) {
            case "health" -> {
                // "desc" = the worst first (CRITICAL, ATTENTION, FIRST_LOAD_WAITING, FIRST_LOAD, OK)
                Comparator<FirmHealth> worstFirst = Comparator.comparing(item -> item.health().level());
                return "asc".equals(direction) ? worstFirst.reversed() : worstFirst;
            }
            case "lagNsu" -> {
                Comparator<FirmHealth> byLag = Comparator.comparing(item -> lag(item.stream()), Comparator.nullsFirst(Comparator.naturalOrder()));
                return "desc".equals(direction) ? byLag.reversed() : byLag;
            }
            case "firmName" -> {
                Comparator<FirmHealth> byName = Comparator.comparing(item -> names.getOrDefault(item.firmId(), ""),
                        String.CASE_INSENSITIVE_ORDER);
                return "desc".equals(direction) ? byName.reversed() : byName;
            }
            default -> throw invalid("sort");
        }
    }

    private Set<NsuHealthLevel> levels(List<String> values) {
        Set<NsuHealthLevel> levels = new java.util.HashSet<>();
        if (values != null) {
            for (String value : values) {
                try {
                    levels.add(NsuHealthLevel.valueOf(value == null ? "" : value.strip()));
                } catch (IllegalArgumentException e) {
                    throw invalid("health");
                }
            }
        }
        return levels;
    }

    private static OffsetDateTime offset(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private BadRequestException invalid(String field) {
        return new BadRequestException("error.capture.filter.invalid", messageService.getMessage("error.capture.filter.invalid"),
                Map.of("invalidField", field));
    }
}
