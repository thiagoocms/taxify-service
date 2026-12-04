package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.auth.Auth;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CollectorToken;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.StatePortalCollectorTokenRepository;
import br.com.cshub.taxify.service.TokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * PES-RN-23: the token the Taxify page hands to the extension ("Conectar"). Restricted to the extension's routes (see
 * {@code CollectorTokenFilter}), valid for {@code TAXIFY_STATE_PORTAL_COLLECTOR_TOKEN_TTL_HOURS} (12 h, so the day's
 * rounds share it, PES-RN-27) and revocable by "Desconectar" (DELETE) - the run's finish never revokes it. A password
 * change or a session revocation (SN-RN-11) also drops it. Only the jti is stored; the token is never logged.
 */
@Service
public class StatePortalCollectorTokenService {

    private static final Logger log = LoggerFactory.getLogger(StatePortalCollectorTokenService.class);

    private final StatePortalAccess access;
    private final StateOutboundProviderRegistry registry;
    private final StatePortalProperties properties;
    private final StatePortalCollectorTokenRepository repository;
    private final TokenService tokenService;
    private final CurrentUserService currentUserService;
    private final MessageService messageService;
    private final Clock clock;

    public StatePortalCollectorTokenService(StatePortalAccess access, StateOutboundProviderRegistry registry,
                                            StatePortalProperties properties, StatePortalCollectorTokenRepository repository,
                                            TokenService tokenService, CurrentUserService currentUserService,
                                            MessageService messageService, Clock clock) {
        this.access = access;
        this.registry = registry;
        this.properties = properties;
        this.repository = repository;
        this.tokenService = tokenService;
        this.currentUserService = currentUserService;
        this.messageService = messageService;
        this.clock = clock;
    }

    public CollectorToken issue(String uf) {
        User user = currentUserService.getCurrentUser().orElseThrow();
        UUID firmId = user.getAccountingFirm().getId();
        access.requireCollector(firmId);
        String normalized = requirePe(uf);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime expiresAt = now.plusHours(properties.getCollector().getTokenTtlHours());
        String jti = UUID.randomUUID().toString();
        repository.insert(jti, firmId, user.getId(), normalized, now, expiresAt);
        String token = tokenService.generateCollectorToken(new Auth(user), jti, normalized,
                now.atZone(ClockConfig.RECIFE).toInstant(), expiresAt.atZone(ClockConfig.RECIFE).toInstant());
        log.info("stateportal.collector.token.issued firm={} user={} ttlHours={}", firmId, user.getId(),
                properties.getCollector().getTokenTtlHours());
        return new CollectorToken(token, expiresAt.atZone(ClockConfig.RECIFE).toOffsetDateTime());
    }

    /** "Desconectar": idempotent; works with the collector off too (nothing is left behind). */
    public void revoke(String uf) {
        User user = currentUserService.getCurrentUser().orElseThrow();
        int revoked = repository.revokeAll(user.getId(), requirePe(uf), LocalDateTime.now(clock));
        log.info("stateportal.collector.token.revoked firm={} user={} tokens={}", user.getAccountingFirm().getId(),
                user.getId(), revoked);
    }

    /** The filter's check: the jti is of this user, not revoked and valid. */
    public boolean active(String jti, UUID userId) {
        return jti != null && userId != null && repository.active(jti, userId, LocalDateTime.now(clock));
    }

    public int purgeExpired() {
        return repository.purge(LocalDateTime.now(clock).minusDays(1));
    }

    private String requirePe(String uf) {
        String normalized = StateOutboundProviderRegistry.normalize(uf);
        if (!"PE".equals(normalized) || registry.byUf(normalized).isEmpty()) {
            throw new ResourceNotFoundException("error.stateportal.provider.not.found",
                    messageService.getMessage("error.stateportal.provider.not.found"));
        }
        return normalized;
    }
}
