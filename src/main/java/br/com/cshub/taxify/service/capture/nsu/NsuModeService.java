package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.Map;
import java.util.HashMap;

/**
 * Which mode the SIEG captures in for each firm (NSU-RN-01, 14, 15): {@code PERIOD} (no NSU row, the row off, or
 * {@code TAXIFY_SIEG_NSU_ENABLED=false}), {@code PARALLEL} (NSU on and both modes running until
 * {@code parallel_until}) or {@code NSU} (the period mode no longer does the daily capture, the event sweep nor the
 * NFS-e of the firm - only the queue). Only the platform changes it.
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

    public Mode modeOf(Row row) {
        if (!properties.isEnabled() || row == null || !row.enabled() || !RetrievalMode.NSU.name().equals(row.retrievalMode())) {
            return Mode.PERIOD;
        }
        LocalDate today = LocalDate.now(clock);
        return row.parallelUntil() != null && !row.parallelUntil().isBefore(today) ? Mode.PARALLEL : Mode.NSU;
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
     * The platform's choice (PUT capture-providers): {@code NSU} turns the row on from today, with the parallel until
     * {@code parallelUntil} (default today + {@code TAXIFY_SIEG_NSU_PARALLEL_DAYS}); {@code PERIOD} turns it off (the
     * stream and its cursor stay, to continue if turned on again).
     */
    public Row configure(UUID firmId, RetrievalMode mode, LocalDate parallelUntil, String actor) {
        LocalDate today = LocalDate.now(clock);
        boolean nsu = mode == RetrievalMode.NSU;
        Optional<Row> current = row(firmId);
        LocalDate validFrom = nsu ? current.filter(Row::enabled).map(Row::validFrom).orElse(today) : current.map(Row::validFrom).orElse(null);
        LocalDate until = nsu ? (parallelUntil != null ? parallelUntil
                : current.filter(Row::enabled).map(Row::parallelUntil).orElse(today.plusDays(properties.getParallelDays())))
                : current.map(Row::parallelUntil).orElse(null);
        repository.upsert(firmId, provider.providerKey(), nsu ? RetrievalMode.NSU.name() : RetrievalMode.PERIOD.name(), nsu,
                validFrom, until, actor, LocalDateTime.now(clock));
        return row(firmId).orElseThrow();
    }
}
