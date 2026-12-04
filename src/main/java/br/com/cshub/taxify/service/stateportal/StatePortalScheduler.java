package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.certificate.FirmCertificate;
import br.com.cshub.taxify.repository.FirmCertificateRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.RoutineGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The routines of the state portal capture (spec 2026-12-04):
 * <ul>
 *   <li>light, every minute: collector runs without heartbeat for 10 min become ABANDONED (6.7), and once an hour the
 *       session telemetry older than 180 days and the expired collector tokens are deleted - only with the collector ceiling on;</li>
 *   <li>daily ({@code TAXIFY_STATE_PORTAL_LINKED_CRON}, Recife, before the Fronteira's 7h): the linked list of each firm
 *       with the collector on and the accountant's e-CPF - only with {@code TAXIFY_STATE_PORTAL_LINKED_ENABLED}; a blocked
 *       firm is skipped (RoutineGate) and one firm's failure never stops the others.</li>
 * </ul>
 * Safe with two instances: the abandon and the purge are idempotent, the linked read is reserved per firm.
 */
@Component
public class StatePortalScheduler {

    private static final Logger log = LoggerFactory.getLogger(StatePortalScheduler.class);

    private final StatePortalProperties properties;
    private final StatePortalCollectorService collectorService;
    private final StatePortalTelemetryService telemetryService;
    private final StatePortalLinkedService linkedService;
    private final StatePortalCollectorTokenService tokenService;
    private final FirmCertificateRepository certificateRepository;
    private final FirmAccessService firmAccessService;
    private final boolean maintenanceEnabled;
    private final AtomicBoolean linkedRunning = new AtomicBoolean(false);
    private final AtomicBoolean maintenanceRunning = new AtomicBoolean(false);
    private int ticks;

    public StatePortalScheduler(StatePortalProperties properties, StatePortalCollectorService collectorService,
                                StatePortalTelemetryService telemetryService, StatePortalLinkedService linkedService,
                                StatePortalCollectorTokenService tokenService,
                                FirmCertificateRepository certificateRepository, FirmAccessService firmAccessService,
                                @Value("${taxify.state-portal.maintenance-enabled:true}") boolean maintenanceEnabled) {
        this.properties = properties;
        this.collectorService = collectorService;
        this.telemetryService = telemetryService;
        this.linkedService = linkedService;
        this.tokenService = tokenService;
        this.certificateRepository = certificateRepository;
        this.firmAccessService = firmAccessService;
        this.maintenanceEnabled = maintenanceEnabled;
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT2M")
    public void maintenance() {
        if (!maintenanceEnabled || !properties.isImportEnabled() || !properties.getCollector().isEnabled()
                || !maintenanceRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            int abandoned = collectorService.abandonStale();
            if (abandoned > 0) {
                log.info("stateportal.collector.abandoned runs={}", abandoned);
            }
            if (ticks++ % 60 == 0) {
                int purged = telemetryService.purge();
                int tokens = tokenService.purgeExpired();
                if (purged > 0 || tokens > 0) {
                    log.info("stateportal.maintenance.purged telemetryRows={} expiredTokens={}", purged, tokens);
                }
            }
        } catch (RuntimeException e) {
            log.warn("stateportal.maintenance.failed error={}", e.getClass().getSimpleName());
        } finally {
            maintenanceRunning.set(false);
        }
    }

    @Scheduled(cron = "${taxify.state-portal.linked.cron:0 40 6 * * *}", zone = "America/Recife")
    public void linkedTick() {
        if (!properties.getLinked().isEnabled() || !properties.isImportEnabled() || !properties.getCollector().isEnabled()) {
            return;
        }
        if (!linkedRunning.compareAndSet(false, true)) {
            log.info("stateportal.linked.sync still running - skipped");
            return;
        }
        Thread.ofVirtual().name("stateportal-linked-daily").start(() -> {
            try {
                syncAll();
            } catch (RuntimeException e) {
                log.warn("stateportal.linked.round.failed error={}", e.getClass().getSimpleName());
            } finally {
                linkedRunning.set(false);
            }
        });
    }

    void syncAll() {
        RoutineGate gate = firmAccessService.routineGate("state-portal-linked");
        Set<UUID> served = new HashSet<>();
        for (FirmCertificate certificate : certificateRepository.findAllActive()) {
            UUID firmId = certificate.getAccountingFirm().getId();
            if (!served.add(firmId) || !gate.allowsFirm(firmId)) {
                continue;
            }
            try {
                linkedService.syncScheduled(firmId);
            } catch (RuntimeException e) {
                log.warn("stateportal.linked.sync.failed firm={} error={}", firmId, e.getClass().getSimpleName());
            }
        }
        gate.logSkipped();
    }
}
