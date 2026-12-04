package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.domain.stateportal.SessionDurationStats;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.Expiry;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.Percentiles;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.SessionTelemetryCreated;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.SessionTelemetryRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.SessionTelemetrySummary;
import br.com.cshub.taxify.enumerated.SessionEndReason;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.StatePortalTelemetryRepository;
import br.com.cshub.taxify.repository.StatePortalTelemetryRepository.SessionRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The duration of the e-Fisco sessions (Tony, 2026-12-03): the extension reports each session it saw (only instants,
 * counts and a closed end reason), and the summary estimates how long a session lasts and whether it expires by idleness
 * or by absolute time - to tune the rounds' interval later, never with a keep-alive. Scoped by the firm; 180 days.
 */
@Service
public class StatePortalTelemetryService {

    private static final Logger log = LoggerFactory.getLogger(StatePortalTelemetryService.class);

    public static final int RETENTION_DAYS = 180;
    /** Nothing a session reports may be further than this from now (a broken clock or a forged body). */
    static final Duration MAX_SKEW = Duration.ofDays(2);

    private final StatePortalAccess access;
    private final StatePortalTelemetryRepository repository;
    private final CurrentUserService currentUserService;
    private final MessageService messageService;
    private final Clock clock;

    public StatePortalTelemetryService(StatePortalAccess access, StatePortalTelemetryRepository repository,
                                       CurrentUserService currentUserService, MessageService messageService, Clock clock) {
        this.access = access;
        this.repository = repository;
        this.currentUserService = currentUserService;
        this.messageService = messageService;
        this.clock = clock;
    }

    public SessionTelemetryCreated record(SessionTelemetryRequest request) {
        return record(null, request);
    }

    /** {@code POST /{uf}/session-stats} (only PE has a provider). */
    public SessionTelemetryCreated record(String uf, SessionTelemetryRequest request) {
        User user = currentUserService.getCurrentUser().orElseThrow();
        UUID firmId = user.getAccountingFirm().getId();
        access.requireCollector(firmId);
        LocalDateTime now = LocalDateTime.now(clock);
        if ((uf != null && !"PE".equals(br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry.normalize(uf)))
                || request == null || request.sessionStartedAt() == null) {
            throw badRequest();
        }
        LocalDateTime started = recife(request.sessionStartedAt());
        LocalDateTime firstOk = recife(request.firstOkAt());
        LocalDateTime lastOk = recife(request.lastOkAt());
        LocalDateTime ended = recife(request.endedDetectedAt());
        for (LocalDateTime at : new LocalDateTime[]{started, firstOk, lastOk, ended}) {
            if (at != null && (at.isAfter(now.plus(MAX_SKEW)) || at.isBefore(now.minusDays(RETENTION_DAYS)))) {
                throw badRequest();
            }
        }
        if ((firstOk != null && firstOk.isBefore(started)) || (lastOk != null && lastOk.isBefore(started))
                || (ended != null && ended.isBefore(started))) {
            throw badRequest();
        }
        String reason = endReason(request.endReason());
        UUID id = UUID.randomUUID();
        repository.insert(new SessionRow(id, firmId, user.getId(), request.collectionRunId(), started, firstOk, lastOk, ended,
                reason, nonNegative(request.requestsOk()), seconds(request.maxIdleMs()),
                seconds(request.idleBeforeEndMs())), now);
        log.info("stateportal.session.telemetry firm={} user={} run={} endReason={} requestsOk={}", firmId, user.getId(),
                request.collectionRunId(), reason, nonNegative(request.requestsOk()));
        return new SessionTelemetryCreated(id);
    }

    /** @param days the window (default 30, at most 180) */
    public SessionTelemetrySummary summary(Integer days) {
        UUID firmId = currentUserService.getCurrentUser().orElseThrow().getAccountingFirm().getId();
        access.requireCollector(firmId);
        int window = days == null ? 30 : days;
        if (window < 1 || window > RETENTION_DAYS) {
            throw badRequest();
        }
        LocalDate from = LocalDate.now(clock).minusDays(window);
        List<SessionRow> rows = repository.since(firmId, from.atStartOfDay());
        List<SessionDurationStats.Sample> samples = new ArrayList<>();
        Map<String, Long> byReason = new LinkedHashMap<>();
        for (SessionEndReason reason : SessionEndReason.values()) {
            byReason.put(reason.name(), 0L);
        }
        for (SessionRow row : rows) {
            samples.add(new SessionDurationStats.Sample(seconds(row.startedAt(), row.lastOkAt()),
                    seconds(row.startedAt(), row.endedDetectedAt()),
                    row.idleBeforeEndS() == null ? null : row.idleBeforeEndS().longValue()));
            if (row.endReason() != null) {
                byReason.merge(row.endReason(), 1L, Long::sum);
            }
        }
        SessionDurationStats.Percentiles min = SessionDurationStats.durationMin(samples);
        SessionDurationStats.Percentiles max = SessionDurationStats.durationMax(samples);
        SessionDurationStats.Expiry expiry = SessionDurationStats.expiry(samples);
        return new SessionTelemetrySummary(rows.size(), from, new Percentiles(min.median(), min.p90()),
                new Percentiles(max.median(), max.p90()), byReason, new Expiry(expiry.kind().name(), expiry.estimateMinutes(),
                expiry.idleSpread(), expiry.durationSpread(), expiry.sessions()));
    }

    /** The retention (the collector's light routine). */
    public int purge() {
        return repository.purge(LocalDateTime.now(clock).minusDays(RETENTION_DAYS));
    }

    private String endReason(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return SessionEndReason.valueOf(value.strip().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException e) {
            throw badRequest();
        }
    }

    private static Long seconds(LocalDateTime from, LocalDateTime to) {
        return from == null || to == null ? null : Math.max(0, Duration.between(from, to).getSeconds());
    }

    private static LocalDateTime recife(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ClockConfig.RECIFE).toLocalDateTime();
    }

    private static int nonNegative(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }

    /** Milliseconds from the extension to whole seconds (negative = 0, capped at a day). */
    private static Integer seconds(Long millis) {
        return millis == null ? null : (int) Math.min(86_400, Math.max(0, millis / 1000));
    }

    private BadRequestException badRequest() {
        return new BadRequestException("error.generic.bad.request", messageService.getMessage("error.generic.bad.request"));
    }
}
