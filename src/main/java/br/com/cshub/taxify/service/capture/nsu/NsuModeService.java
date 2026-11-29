package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.capture.nsu.NsuReach;
import br.com.cshub.taxify.enumerated.ParallelExitKind;
import br.com.cshub.taxify.enumerated.ParallelExitReason;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Which mode the SIEG captures in for each firm (NSU-RN-01, 14, 15; N2-RN-01): {@code PERIOD} (no NSU row, the row
 * off, or {@code TAXIFY_SIEG_NSU_ENABLED=false}), {@code PARALLEL} (NSU on and both modes running while the exit of the
 * parallel is not approved) or {@code NSU} (on, with {@code parallel_exit_approved_at}: the period mode no longer does
 * the daily capture, the event sweep nor the NFS-e of the firm - only the queue). {@code parallel_until} is only the
 * target date: past it without approval the firm stays in {@code PARALLEL} and is {@link #overdue}. Only the platform
 * changes it.
 */
@Service
public class NsuModeService {

    /** The mode of the SIEG channel on the panel. */
    public enum Mode { PERIOD, PARALLEL, NSU }

    private final FirmCaptureProviderRepository repository;
    private final SiegNsuProperties properties;
    private final CursorCaptureProvider provider;
    private final Clock clock;

    public NsuModeService(FirmCaptureProviderRepository repository, SiegNsuProperties properties, CursorCaptureProvider provider,
                          Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.provider = provider;
        this.clock = clock;
    }

    public boolean globallyEnabled() {
        return properties.isEnabled();
    }

    /** {@code TAXIFY_SIEG_NSU_SENTINEL_COUNT_ENABLED} (N2-RN-11). */
    public boolean sentinelCountEnabled() {
        return properties.isSentinelCountEnabled();
    }

    /**
     * N2-RN-10a: the months the NSU reaches today (from the month limit to the current one) - a queued period request
     * of one of them only downloads what is missing.
     */
    public List<YearMonth> reachMonths() {
        return NsuReach.of(LocalDate.now(clock), properties.getStartMonthsBack(), ClockConfig.RECIFE).months(YearMonth.now(clock));
    }

    /** {@code TAXIFY_SIEG_NSU_PARALLEL_DAYS}: the default length of the parallel. */
    public int parallelDays() {
        return properties.getParallelDays();
    }

    public Optional<Row> row(UUID firmId) {
        return repository.find(firmId, provider.providerKey());
    }

    /** The firms the NSU stream serves now. */
    public List<Row> activeFirms() {
        if (!properties.isEnabled()) {
            return List.of();
        }
        return repository.findEnabled(provider.providerKey(), RetrievalMode.NSU.name());
    }

    public Mode mode(UUID firmId) {
        if (!properties.isEnabled()) {
            return Mode.PERIOD; // no query while the NSU is off (a request may already hold its connection)
        }
        return row(firmId).map(this::modeOf).orElse(Mode.PERIOD);
    }

    /** N2-RN-01: the approval of the exit decides between PARALLEL and NSU - never the date. */
    public Mode modeOf(Row row) {
        if (!properties.isEnabled() || row == null || !row.enabled() || !RetrievalMode.NSU.name().equals(row.retrievalMode())) {
            return Mode.PERIOD;
        }
        return row.exitApproved() ? Mode.NSU : Mode.PARALLEL;
    }

    /** N2-RN-01: in the parallel past its target date ({@code parallel_until} before today, Recife) without approval. */
    public boolean overdue(Row row) {
        return modeOf(row) == Mode.PARALLEL && row.parallelUntil() != null && row.parallelUntil().isBefore(LocalDate.now(clock));
    }

    public boolean nsuOn(UUID firmId) {
        return mode(firmId) != Mode.PERIOD;
    }

    /** NSU-RN-15: the firms whose daily period capture is replaced by the NSU (on and out of the parallel). */
    public Set<UUID> firmsReplacingPeriod() {
        Set<UUID> firms = new HashSet<>();
        for (Row row : activeFirms()) {
            if (modeOf(row) == Mode.NSU) {
                firms.add(row.firmId());
            }
        }
        return firms;
    }

    /** The firms (among {@code firmIds}) in each mode other than PERIOD. */
    public Map<UUID, Mode> modes(Collection<UUID> firmIds) {
        Map<UUID, Mode> modes = new HashMap<>();
        for (Row row : activeFirms()) {
            if (firmIds.contains(row.firmId())) {
                modes.put(row.firmId(), modeOf(row));
            }
        }
        return modes;
    }

    /**
     * The platform's choice (PUT capture-providers): {@code NSU} turns the row on from today, with the parallel's target
     * date {@code parallelUntil} (default today + {@code TAXIFY_SIEG_NSU_PARALLEL_DAYS}); {@code PERIOD} turns it off
     * (the stream and its cursor stay, to continue if turned on again). A row already on keeps its {@code parallelUntil}
     * when none comes (a null one too: NSU direct stays direct). {@link #configureNsuWithoutParallel} = NSU direct.
     * N2-RN-03: {@code PERIOD} clears the exit approval; {@code NSU} with a {@code parallelUntil} from today on, on a row
     * already approved, clears it too (back to {@code PARALLEL}) and starts the criterion's streak again today.
     */
    @Transactional
    public Row configure(UUID firmId, RetrievalMode mode, LocalDate parallelUntil, String actor) {
        LocalDate today = LocalDate.now(clock);
        Optional<Row> current = row(firmId);
        // already on: keep its parallel end - also a null one (NSU direct), so a re-save does not start a parallel
        LocalDate until = mode != RetrievalMode.NSU ? current.map(Row::parallelUntil).orElse(null)
                : parallelUntil != null ? parallelUntil
                : current.filter(Row::enabled).isPresent() ? current.get().parallelUntil()
                : today.plusDays(properties.getParallelDays());
        save(firmId, mode, current, until, actor);
        boolean backToParallel = mode == RetrievalMode.NSU && parallelUntil != null && !parallelUntil.isBefore(today);
        if (mode != RetrievalMode.NSU || backToParallel) {
            repository.clearExit(firmId, provider.providerKey(), today);
        }
        return row(firmId).orElseThrow();
    }

    /**
     * N2-RN-17: the firm's key changed with the NSU out of the parallel - back to {@code PARALLEL} (the approval cleared,
     * the target date today + {@code TAXIFY_SIEG_NSU_PARALLEL_DAYS}, the streak from today), so the period mode captures
     * again while the new account proves itself. A firm already in the parallel (or off) is left as it is.
     *
     * @return whether the firm went back to the parallel
     */
    @Transactional
    public boolean backToParallel(UUID firmId, String actor) {
        Optional<Row> current = row(firmId);
        if (current.isEmpty() || modeOf(current.get()) != Mode.NSU) {
            return false;
        }
        configure(firmId, RetrievalMode.NSU, LocalDate.now(clock).plusDays(properties.getParallelDays()), actor);
        return true;
    }

    /**
     * NSU direct: the row on (from today, or since when it was already on) with no parallel ({@code parallel_until}
     * null), so the mode is {@code NSU} at once: counts as the exit approval, kind {@code DIRECT} (N2-RN-02). An approval
     * already recorded is kept.
     */
    @Transactional
    public Row configureNsuWithoutParallel(UUID firmId, String actor) {
        save(firmId, RetrievalMode.NSU, row(firmId), null, actor);
        approveExit(firmId, ParallelExitKind.DIRECT, null, null, actor);
        return row(firmId).orElseThrow();
    }

    /**
     * Records the exit of the parallel (N2-RN-02) if none is recorded yet. Returns whether this call wrote it (false =
     * another request or instance approved first, or the row is off).
     */
    public boolean approveExit(UUID firmId, ParallelExitKind kind, ParallelExitReason reason, String snapshot, String actor) {
        return repository.approveExit(firmId, provider.providerKey(), clock.instant(), actor, kind.name(),
                reason == null ? null : reason.name(), snapshot, LocalDateTime.now(clock)) > 0;
    }

    private void save(UUID firmId, RetrievalMode mode, Optional<Row> current, LocalDate parallelUntil, String actor) {
        LocalDate today = LocalDate.now(clock);
        boolean nsu = mode == RetrievalMode.NSU;
        LocalDate validFrom = nsu ? current.filter(Row::enabled).map(Row::validFrom).orElse(today) : current.map(Row::validFrom).orElse(null);
        repository.upsert(firmId, provider.providerKey(), nsu ? RetrievalMode.NSU.name() : RetrievalMode.PERIOD.name(), nsu,
                validFrom, parallelUntil, actor, LocalDateTime.now(clock));
    }
}
