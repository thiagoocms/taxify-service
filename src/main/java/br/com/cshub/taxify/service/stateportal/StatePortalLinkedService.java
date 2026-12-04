package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.LinkedCompany;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.LinkedList;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.RefreshResponse;
import br.com.cshub.taxify.enumerated.LinkedSyncStatus;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.repository.CaptureLeaseRepository;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository;
import br.com.cshub.taxify.repository.StatePortalLinkedRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * The firm's linked list (spec 2026-12-04, PES-RN-22, route 6.8): "Empresas sob Responsabilidade" read in the e-Fisco
 * with the Fronteira's login, once a day and on the ADMIN's "Atualizar lista" (at least 1 h between reads), reserved per
 * firm between instances. Only the match with the firm's companies is kept (and how many did not match, never their
 * CNPJ). A failure or an empty list keeps the previous list.
 */
@Service
public class StatePortalLinkedService {

    private static final Logger log = LoggerFactory.getLogger(StatePortalLinkedService.class);

    private final StatePortalAccess access;
    private final StateOutboundProviderRegistry registry;
    private final StatePortalProperties properties;
    private final StatePortalLinkedRepository linkedRepository;
    private final StatePortalCompanyRepository companyRepository;
    private final CaptureLeaseRepository leases;
    private final LinkedCompaniesReader reader;
    private final StatePortalScope scope;
    private final CurrentUserService currentUserService;
    private final TenantAccessService tenantAccess;
    private final MessageService messageService;
    private final Clock clock;
    private Executor executor = task -> Thread.ofVirtual().name("stateportal-linked").start(task);

    public StatePortalLinkedService(StatePortalAccess access, StateOutboundProviderRegistry registry,
                                    StatePortalProperties properties, StatePortalLinkedRepository linkedRepository,
                                    StatePortalCompanyRepository companyRepository, CaptureLeaseRepository leases,
                                    LinkedCompaniesReader reader, StatePortalScope scope, CurrentUserService currentUserService,
                                    TenantAccessService tenantAccess, MessageService messageService, Clock clock) {
        this.access = access;
        this.registry = registry;
        this.properties = properties;
        this.linkedRepository = linkedRepository;
        this.companyRepository = companyRepository;
        this.leases = leases;
        this.reader = reader;
        this.scope = scope;
        this.currentUserService = currentUserService;
        this.tenantAccess = tenantAccess;
        this.messageService = messageService;
        this.clock = clock;
    }

    /** Tests run the read in the calling thread. */
    public void setExecutor(Executor executor) {
        this.executor = executor;
    }

    /** 6.8 GET: the last read and the companies of the scope with their match. */
    public LinkedList linked(String uf) {
        UUID firmId = firm();
        access.requireCollector(firmId);
        requirePe(uf);
        Optional<StatePortalLinkedRepository.SyncRow> sync = linkedRepository.sync(firmId);
        StatePortalScope.Snapshot snapshot = scope.load(firmId, tenantAccess.getRestrictedUserId().orElse(null), null);
        List<LinkedCompany> companies = new ArrayList<>();
        for (StatePortalScope.CompanyView company : snapshot.companies()) {
            if (company.applies() && "PE".equals(company.provider().uf())) {
                companies.add(new LinkedCompany(company.row().companyId(), company.row().name(),
                        Boolean.TRUE.equals(company.linked())));
            }
        }
        return new LinkedList(sync.map(s -> offset(s.readAt())).orElse(null), sync.map(StatePortalLinkedRepository.SyncRow::status)
                .orElse(null), sync.map(StatePortalLinkedRepository.SyncRow::lastErrorCode).orElse(null),
                sync.map(StatePortalLinkedRepository.SyncRow::matchedCount).orElse(0),
                sync.map(StatePortalLinkedRepository.SyncRow::unmatchedCount).orElse(0), companies);
    }

    /** 6.8 POST (ADMIN): 202 STARTED or ALREADY_RUNNING; 429 too soon; 409 without the e-CPF. */
    public RefreshResponse refresh(String uf) {
        UUID firmId = firm();
        access.requireCollector(firmId);
        requirePe(uf);
        if (!properties.getLinked().isEnabled()) {
            throw new ResourceNotFoundException("error.stateportal.linked.disabled",
                    messageService.getMessage("error.stateportal.linked.disabled"));
        }
        if (!reader.hasCredential(firmId)) {
            throw new ConflictException("error.stateportal.credential.missing",
                    messageService.getMessage("error.stateportal.credential.missing"));
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<LocalDateTime> attempted = linkedRepository.sync(firmId).map(StatePortalLinkedRepository.SyncRow::attemptedAt);
        if (attempted.isPresent()) {
            LocalDateTime allowed = attempted.get().plusMinutes(properties.getLinked().getMinMinutesBetweenReads());
            if (allowed.isAfter(now)) {
                throw new TooManyRequestsException("error.stateportal.linked.too.soon",
                        messageService.getMessage("error.stateportal.linked.too.soon"), Map.of("retryAt", offset(allowed)));
            }
        }
        String owner = reserve(firmId);
        if (owner == null) {
            return new RefreshResponse("ALREADY_RUNNING");
        }
        linkedRepository.markAttempt(firmId, now);
        try {
            executor.execute(() -> runReserved(firmId, owner));
        } catch (RuntimeException e) {
            leases.release(CaptureLeaseRepository.Table.STATE_PORTAL_LINKED, firmId, owner);
            throw e;
        }
        return new RefreshResponse("STARTED");
    }

    /** The daily routine for one firm (the scheduler): skipped when another instance holds it or a read was too recent. */
    public void syncScheduled(UUID firmId) {
        if (!access.collectorEnabledFor(firmId) || !reader.hasCredential(firmId)) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<LocalDateTime> attempted = linkedRepository.sync(firmId).map(StatePortalLinkedRepository.SyncRow::attemptedAt);
        if (attempted.isPresent() && attempted.get().plusMinutes(properties.getLinked().getMinMinutesBetweenReads()).isAfter(now)) {
            return;
        }
        String owner = reserve(firmId);
        if (owner == null) {
            return;
        }
        linkedRepository.markAttempt(firmId, now);
        runReserved(firmId, owner);
    }

    private String reserve(UUID firmId) {
        Instant now = clock.instant();
        leases.ensure(CaptureLeaseRepository.Table.STATE_PORTAL_LINKED, firmId, now);
        String owner = UUID.randomUUID().toString();
        boolean reserved = leases.reserve(CaptureLeaseRepository.Table.STATE_PORTAL_LINKED, firmId, owner, now,
                now.plus(Duration.ofMinutes(properties.getLinked().getLeaseMinutes())));
        return reserved ? owner : null;
    }

    /** The read itself, with the firm reserved; the reservation is always given back. */
    void runReserved(UUID firmId, String owner) {
        long started = System.nanoTime();
        String status;
        String code = null;
        int matched = 0;
        int unmatched = 0;
        try {
            Set<String> documents = reader.read(firmId);
            Map<String, UUID> byCnpj = new HashMap<>();
            companyRepository.companies(firmId, null).forEach(row -> {
                if (row.cnpj() != null) {
                    byCnpj.putIfAbsent(row.cnpj(), row.companyId());
                }
            });
            Set<UUID> matchedIds = new java.util.LinkedHashSet<>();
            for (String document : documents) {
                UUID companyId = byCnpj.get(document);
                if (companyId == null) {
                    unmatched++;
                } else {
                    matchedIds.add(companyId);
                }
            }
            matched = matchedIds.size();
            linkedRepository.saveSuccess(firmId, matchedIds, unmatched, LocalDateTime.now(clock));
            status = LinkedSyncStatus.OK.name();
        } catch (LinkedCompaniesReader.ReadFailure e) {
            status = e.blocked() ? LinkedSyncStatus.BLOCKED.name() : LinkedSyncStatus.ERROR.name();
            code = e.code();
            saveFailure(firmId, status, code);
        } catch (RuntimeException e) {
            status = LinkedSyncStatus.ERROR.name();
            code = "INTERNAL_ERROR";
            saveFailure(firmId, status, code);
        } finally {
            leases.release(CaptureLeaseRepository.Table.STATE_PORTAL_LINKED, firmId, owner);
        }
        log.info("stateportal.linked.sync firm={} status={} matched={} unmatched={} code={} ms={}", firmId, status, matched,
                unmatched, code, (System.nanoTime() - started) / 1_000_000);
    }

    private void saveFailure(UUID firmId, String status, String code) {
        try {
            linkedRepository.saveFailure(firmId, status, code);
        } catch (RuntimeException e) {
            log.warn("stateportal.linked.status.failed firm={} error={}", firmId, e.getClass().getSimpleName());
        }
    }

    private void requirePe(String uf) {
        if (!"PE".equals(StateOutboundProviderRegistry.normalize(uf)) || registry.byUf(uf).isEmpty()) {
            throw new ResourceNotFoundException("error.stateportal.provider.not.found",
                    messageService.getMessage("error.stateportal.provider.not.found"));
        }
    }

    private UUID firm() {
        return currentUserService.getCurrentUser().orElseThrow().getAccountingFirm().getId();
    }

    private static java.time.OffsetDateTime offset(LocalDateTime value) {
        return value == null ? null : value.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }
}
