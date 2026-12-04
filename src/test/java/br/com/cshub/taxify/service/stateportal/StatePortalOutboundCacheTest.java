package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Incident of 04/12: reloads of /coverage read the outgoing notes of a firm at most once per interval. */
class StatePortalOutboundCacheTest {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);

    private final StatePortalCompanyRepository repository = mock(StatePortalCompanyRepository.class);
    private final StatePortalProperties properties = new StatePortalProperties();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-04T12:00:00Z"));
    private final StatePortalOutboundCache cache = new StatePortalOutboundCache(repository, properties, clock);
    private final UUID firm = UUID.randomUUID();
    private final List<UUID> companies = List.of(UUID.randomUUID(), UUID.randomUUID());

    @Test
    void readsOncePerIntervalPerFirmAndAgainAfterItOrAnImport() {
        when(repository.outbound(any(), any(), any())).thenReturn(Map.of());
        cache.outbound(firm, companies, TODAY, 90);
        cache.outbound(firm, companies, TODAY, 90);
        cache.outbound(firm, companies.subList(0, 1), TODAY, 90);
        verify(repository, times(1)).outbound(any(), any(), any());

        clock.now = clock.now.plusSeconds(61);
        cache.outbound(firm, companies, TODAY, 90);
        verify(repository, times(2)).outbound(any(), any(), any());

        cache.evict(firm);
        cache.outbound(firm, companies, TODAY, 90);
        verify(repository, times(3)).outbound(any(), any(), any());

        // a company the cached read did not include goes to the database
        cache.outbound(firm, List.of(UUID.randomUUID()), TODAY, 90);
        verify(repository, times(4)).outbound(any(), any(), any());
    }

    @Test
    void zeroSecondsTurnsTheCacheOff() {
        properties.setCoverageCacheSeconds(0);
        when(repository.outbound(any(), any(), any())).thenReturn(Map.of());
        cache.outbound(firm, companies, TODAY, 90);
        cache.outbound(firm, companies, TODAY, 90);
        verify(repository, times(2)).outbound(any(), any(), any());
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return RECIFE;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
