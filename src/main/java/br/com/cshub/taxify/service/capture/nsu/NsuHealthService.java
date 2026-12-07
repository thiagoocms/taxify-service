package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.capture.nsu.NsuHealth;
import br.com.cshub.taxify.domain.fiscaldocument.ProviderKey;
import br.com.cshub.taxify.enumerated.RecoveryTaskOrigin;
import br.com.cshub.taxify.enumerated.RecoveryTaskStatus;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository.OpenCounts;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository.Stream;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository.DayStats;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import br.com.cshub.taxify.repository.RecoveryTaskRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * N2-RN-37: the health of the NSU streams of many firms at once, a fixed number of queries whatever the number of
 * firms (streams, the day's counters, the open read failures and the open gap recoveries - one each), calculated on
 * every read from what the stream says ({@link NsuHealth}). Counts and codes only: no company, document or key.
 */
@Service
public class NsuHealthService {

    /** NSU-RN-10: how long an NSU not delivered whose reconsulta expired keeps the stream in GAP_NOT_RECOVERED. */
    static final Duration NOT_DELIVERED_LOST_WINDOW = Duration.ofHours(24);

    /** One firm's stream, as the screens and the alert need it. {@code stream} is null while it never ran. */
    public record FirmHealth(UUID firmId, Row row, NsuModeService.Mode mode, Stream stream, NsuHealth.Result health, OpenCounts readFailures,
                             DayStats today, boolean overdue, Instant lastUpToDateAt) {

        public int readFailuresOpen() {
            return readFailures.open();
        }
    }

    private final NsuModeService modeService;
    private final CaptureStreamRepository streamRepository;
    private final CaptureStreamStatsRepository statsRepository;
    private final CaptureReadFailureRepository failureRepository;
    private final RecoveryTaskRepository taskRepository;
    private final SiegNsuProperties properties;
    private final Clock clock;

    public NsuHealthService(NsuModeService modeService, CaptureStreamRepository streamRepository,
                            CaptureStreamStatsRepository statsRepository, CaptureReadFailureRepository failureRepository,
                            RecoveryTaskRepository taskRepository, SiegNsuProperties properties, Clock clock) {
        this.modeService = modeService;
        this.streamRepository = streamRepository;
        this.statsRepository = statsRepository;
        this.failureRepository = failureRepository;
        this.taskRepository = taskRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /** Every firm with the NSU on. */
    @Transactional(readOnly = true)
    public Map<UUID, FirmHealth> evaluateAll() {
        return evaluate(modeService.activeFirms());
    }

    /** The firms among {@code firmIds} that have the NSU on (the others are in the period mode and have no health). */
    @Transactional(readOnly = true)
    public Map<UUID, FirmHealth> evaluateFirms(Collection<UUID> firmIds) {
        return evaluate(modeService.activeFirms().stream().filter(row -> firmIds.contains(row.firmId())).toList());
    }

    private Map<UUID, FirmHealth> evaluate(List<Row> rows) {
        Map<UUID, FirmHealth> result = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            return result;
        }
        Instant now = clock.instant();
        List<UUID> firmIds = rows.stream().map(Row::firmId).toList();
        Map<UUID, Stream> streams = new HashMap<>();
        for (Stream stream : streamRepository.findFirmStreams(firmIds, ProviderKey.SIEG.value(), RetrievalMode.NSU.name())) {
            streams.put(UUID.fromString(stream.scopeId()), stream);
        }
        List<String> streamIds = streams.values().stream().map(Stream::id).toList();
        Map<String, DayStats> today = statsRepository.dayStats(streamIds, LocalDate.now(clock));
        Map<String, OpenCounts> failures = failureRepository.openCounts(streamIds, now.minus(Duration.ofHours(48)),
                now.minus(NOT_DELIVERED_LOST_WINDOW));
        // recovery_tasks.created_date is the JPA audit (the JVM zone), so the 24 h cut is taken on the same clock
        Set<UUID> gaps = new HashSet<>(taskRepository.findFirmsWithOpenTaskBefore(firmIds, RecoveryTaskOrigin.NSU_GAP,
                RecoveryTaskStatus.PENDING, LocalDateTime.now(clock.withZone(ZoneId.systemDefault())).minusHours(24)));
        NsuHealth.Thresholds limits = new NsuHealth.Thresholds(properties.getHealthAttentionStaleMinutes(),
                properties.getHealthCriticalStaleMinutes(), properties.getHealthCriticalFailures());
        for (Row row : rows) {
            Stream stream = streams.get(row.firmId());
            OpenCounts open = stream == null ? OpenCounts.NONE : failures.getOrDefault(stream.id(), OpenCounts.NONE);
            DayStats day = stream == null ? DayStats.NONE : today.getOrDefault(stream.id(), DayStats.NONE);
            boolean overdue = modeService.overdue(row);
            Instant upToDate = stream == null ? null
                    : stream.lastUpToDateAt() != null ? stream.lastUpToDateAt() : stream.firstLoadDoneAt();
            NsuHealth.Facts facts = new NsuHealth.Facts(stream == null ? null : stream.failureCode(),
                    stream == null ? null : stream.warningCode(), stream == null ? 0 : stream.consecutiveFailures(),
                    stream != null && stream.firstLoadDoneAt() != null, upToDate,
                    // NSU-RN-10: a hole is "not recovered" only once its reconsulta expired
                    gaps.contains(row.firmId()) || open.notDeliveredLost() > 0,
                    open.pendingOverLimit(), open.stillFailing(), day.skippedNsu(), overdue,
                    stream != null && stream.firstLoadWaitingAt() != null, // N2-RN-25: no turn in the last tick
                    stream == null ? null : stream.credentialChangedAt());
            result.put(row.firmId(), new FirmHealth(row.firmId(), row, modeService.modeOf(row), stream,
                    NsuHealth.evaluate(facts, limits, now), open, day, overdue, upToDate));
        }
        return result;
    }
}
