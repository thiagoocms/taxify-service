package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository.OutboundRow;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The outgoing notes of the last 90 days per firm (PES-RN-14), the heaviest read of the coverage, the panel channel and
 * the collector's plan, kept for {@code TAXIFY_STATE_PORTAL_COVERAGE_CACHE_SECONDS} (default 60; 0 = off). Incident of
 * 04/12: reloads of {@code /coverage} must not pile up statements - concurrent requests of the same firm wait for the
 * one reading and reuse its answer. An import that stored notes evicts the firm. Only ids and dates in memory, one entry
 * per firm.
 */
@Component
public class StatePortalOutboundCache {

    private record Entry(Instant at, LocalDate today, Set<UUID> companies, Map<String, OutboundRow> rows) {
    }

    private final StatePortalCompanyRepository repository;
    private final StatePortalProperties properties;
    private final Clock clock;
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final Map<UUID, Object> locks = new ConcurrentHashMap<>();

    public StatePortalOutboundCache(StatePortalCompanyRepository repository, StatePortalProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    public Map<String, OutboundRow> outbound(UUID firmId, Collection<UUID> companyIds, LocalDate today, int recentDays) {
        int seconds = properties.getCoverageCacheSeconds();
        if (seconds <= 0) {
            return read(companyIds, today, recentDays);
        }
        synchronized (locks.computeIfAbsent(firmId, key -> new Object())) {
            Instant now = clock.instant();
            Entry entry = entries.get(firmId);
            if (entry != null && entry.today().equals(today) && entry.at().plusSeconds(seconds).isAfter(now)
                    && entry.companies().containsAll(companyIds)) {
                return entry.rows();
            }
            Map<String, OutboundRow> rows = read(companyIds, today, recentDays);
            entries.put(firmId, new Entry(now, today, Set.copyOf(companyIds), Map.copyOf(rows)));
            return rows;
        }
    }

    /** Notes stored for the firm: the next read goes to the database. */
    public void evict(UUID firmId) {
        entries.remove(firmId);
    }

    private Map<String, OutboundRow> read(Collection<UUID> companyIds, LocalDate today, int recentDays) {
        return repository.outbound(companyIds, today.minusDays(recentDays).atStartOfDay(), today.minusDays(56).atStartOfDay());
    }
}
