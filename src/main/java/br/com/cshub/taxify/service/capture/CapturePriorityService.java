package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.service.capture.nsu.NsuSyncNowService;
import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.domain.capture.CapturePriorityRequest;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.capture.CapturePriorityResponseDTO;
import br.com.cshub.taxify.dto.capture.SyncNowSourceDTO;
import br.com.cshub.taxify.enumerated.SyncNowNotApplicableReason;
import br.com.cshub.taxify.enumerated.SyncNowSource;
import br.com.cshub.taxify.exception.BusinessException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.enumerated.CapturePriorityStatus;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.exception.ServiceUnavailableException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.repository.CapturePriorityRequestRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import br.com.cshub.taxify.service.stateportal.StatePortalSyncNowLine;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * "Sincronizar agora" (CP-RN-15 a CP-RN-20): o pedido põe a empresa no início da fila SIEG - a captura <b>não</b> roda
 * na requisição (o SIEG aceita 2 chamadas por minuto para a aplicação inteira). As verificações seguem a ordem da
 * CP-RN-17; a concorrência é resolvida pela chave única {@code open_key}. O lado do agendador
 * ({@link #prepareTick}, {@link #prioritySlots}, {@link #reserved}, {@link #served}) fica aqui também, para as regras
 * de expirar, cancelar e atender estarem num lugar só. Logs só com ids (CP-RN-19).
 */
@Service
public class CapturePriorityService {

    private static final Logger log = LoggerFactory.getLogger(CapturePriorityService.class);

    private final CapturePriorityRequestRepository repository;
    private final CompanyRepository companyRepository;
    private final CapturePriorityProperties properties;
    private final FiscalXmlSyncProperties syncProperties;
    private final FirmAccessService firmAccessService;
    private final CaptureEntitlement entitlement;
    private final CapturePriorityWriter writer;
    private final CurrentUserService currentUserService;
    private final MessageService messageService;
    private final Clock clock;
    /** Lote de 1: a rodada anterior foi de pedido (a próxima é da fila normal). Em memória, por instância. */
    private final AtomicBoolean lastTickWasPriority = new AtomicBoolean(false);
    private final AtomicBoolean purging = new AtomicBoolean(false);

    public CapturePriorityService(CapturePriorityRequestRepository repository, CompanyRepository companyRepository,
                                  CapturePriorityProperties properties, FiscalXmlSyncProperties syncProperties,
                                  FirmAccessService firmAccessService, CaptureEntitlement entitlement,
                                  CurrentUserService currentUserService, MessageService messageService, Clock clock,
                                  CapturePriorityWriter writer) {
        this.writer = writer;
        this.repository = repository;
        this.companyRepository = companyRepository;
        this.properties = properties;
        this.syncProperties = syncProperties;
        this.firmAccessService = firmAccessService;
        this.entitlement = entitlement;
        this.currentUserService = currentUserService;
        this.messageService = messageService;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ the request (POST sync-now)

    /**
     * @param platform true = rota da plataforma ({@code @PlatformAdminOnly}, qualquer escritório); false = rota do
     *                 escritório ({@code @AdminOnly}, só empresa do próprio escritório - outra responde 404)
     */
    public CapturePriorityResponseDTO request(UUID companyId, boolean platform) {
        User user = currentUser();
        Company company = checkCompany(companyId, platform, user);
        if (properties.isAllSourcesEnabled() && syncNowDispatcher != null) {
            return requestAllSources(company, platform, user);
        }
        // 3: captura SIEG desligada ou o botão desligado
        if (!syncProperties.isEnabled() || !properties.isEnabled()) {
            throw new ServiceUnavailableException("error.capture.priority.unavailable",
                    messageService.getMessage("error.capture.priority.unavailable"));
        }
        // 4: sem direito ao canal SIEG (a mesma regra do agendador)
        if (!entitlement.siegEntitled(companyId)) {
            throw new ConflictException("error.capture.priority.not.in.plan",
                    messageService.getMessage("error.capture.priority.not.in.plan"));
        }
        return queueSieg(company, platform, user).response();
    }

    /**
     * Spec 2026-12-03 (SNA-RN-07, 08): the SIEG decided as before - its refusals 3 to 8 become its line instead of the
     * answer - then the SEFAZ NF-e, SEFAZ CT-e and ADN checked, reserved and started in the background. 409
     * {@code error.capture.syncnow.nothing.applicable} (with {@code sources} at the top) when no source applies.
     */
    private CapturePriorityResponseDTO requestAllSources(Company company, boolean platform, User user) {
        SiegDecision sieg = decideSieg(company, platform, user);
        List<SyncNowSourceDTO> sources = new ArrayList<>(5);
        sources.add(sieg.line());
        sources.addAll(syncNowDispatcher.dispatch(company));
        // spec 2026-12-04: the state portal line (always NOT_APPLICABLE), only with the import on for the firm
        Optional<SyncNowSourceDTO> statePortal = statePortalLine == null ? Optional.empty() : statePortalLine.line(company);
        statePortal.ifPresent(sources::add);
        log.info("capture.syncnow.requested company={} firm={} by={} scope={} sieg={} sefazNfe={} sefazCte={} adn={} statePortal={}",
                company.getId(), company.getAccountingFirm().getId(), user.getId(), platform ? "platform" : "firm",
                sources.get(0).status(), sources.get(1).status(), sources.get(2).status(), sources.get(3).status(),
                statePortal.map(SyncNowSourceDTO::status).orElse(null));
        if (sources.stream().allMatch(SyncNowSourceDTO::notApplicable)) {
            throw new ConflictException("error.capture.syncnow.nothing.applicable",
                    messageService.getMessage("error.capture.syncnow.nothing.applicable"), Map.of("sources", sources));
        }
        CapturePriorityResponseDTO top = sieg.response() == null ? CapturePriorityResponseDTO.sourcesOnly(List.of())
                : sieg.response();
        return top.withSources(List.copyOf(sources));
    }

    /** The SIEG's line (SNA-RN-07) and, when it entered the queue or the NSU resolved it, the fields of before. */
    private SiegDecision decideSieg(Company company, boolean platform, User user) {
        Optional<SyncNowNotApplicableReason> reason = syncNowEligibility.sieg(company);
        if (reason.isPresent()) {
            return new SiegDecision(SyncNowSourceDTO.notApplicable(SyncNowSource.SIEG, reason.get(), notApplicableCode(reason.get())),
                    null);
        }
        try {
            SiegQueued queued = queueSieg(company, platform, user);
            SyncNowSourceDTO line = queued.alreadyOpen() ? SyncNowSourceDTO.alreadyRunning(SyncNowSource.SIEG)
                    : SyncNowSourceDTO.started(SyncNowSource.SIEG);
            return new SiegDecision(line, queued.response());
        } catch (TooManyRequestsException e) {
            Object retryAt = e.getExtras().get("retryAt");
            if ("error.capture.priority.cooldown".equals(e.getCode()) && retryAt instanceof OffsetDateTime at) {
                return new SiegDecision(SyncNowSourceDTO.waiting(SyncNowSource.SIEG, at, e.getCode()), null);
            }
            return new SiegDecision(SyncNowSourceDTO.refused(SyncNowSource.SIEG, e.getCode()), null);
        } catch (ServiceUnavailableException e) {
            // the firm's lock did not come in time
            return new SiegDecision(SyncNowSourceDTO.refused(SyncNowSource.SIEG, codeOf(e)), null);
        }
    }

    private static String notApplicableCode(SyncNowNotApplicableReason reason) {
        return switch (reason) {
            case SOURCE_DISABLED -> "error.capture.priority.unavailable";
            case NOT_IN_PLAN -> "error.capture.priority.not.in.plan";
            default -> null;
        };
    }

    private static String codeOf(BusinessException e) {
        return e.getCode();
    }

    private record SiegDecision(SyncNowSourceDTO line, CapturePriorityResponseDTO response) {
    }

    /** The SIEG's answer of before and whether the company's open request already existed (CP-RN-17 #5). */
    private record SiegQueued(CapturePriorityResponseDTO response, boolean alreadyOpen) {
    }

    private User currentUser() {
        return currentUserService.getCurrentUser()
                .orElseThrow(() -> new ForbiddenException("error.access.denied", messageService.getMessage("error.access.denied")));
    }

    /** 404 for another firm's company (firm route); 1-2: the blocked firm refuses the whole request. */
    private Company checkCompany(UUID companyId, boolean platform, User user) {
        if (!platform && user.getAccountingFirm() == null) {
            throw new ForbiddenException("error.access.denied", messageService.getMessage("error.access.denied"));
        }
        Company company = companyRepository.findById(companyId).filter(found -> !found.isDeleted())
                .orElseThrow(this::companyNotFound);
        UUID firmId = company.getAccountingFirm().getId();
        if (!platform && !firmId.equals(user.getAccountingFirm().getId())) {
            throw companyNotFound();
        }

        // 1-2: escritório bloqueado (a rota do escritório já para no filtro de somente leitura - F1-RN-08)
        if (!firmAccessService.accessOf(firmId).allowsAutomaticRoutines()) {
            if (platform) {
                throw new ConflictException("error.capture.priority.firm.blocked",
                        messageService.getMessage("error.capture.priority.firm.blocked"));
            }
            throw new ForbiddenException("error.firm.access.blocked", messageService.getMessage("error.firm.access.blocked"));
        }
        return company;
    }

    /** NSU-RN-27 and CP-RN-17 #5 to #8: the SIEG part after its switch and plan were checked. */
    private SiegQueued queueSieg(Company company, boolean platform, User user) {
        UUID companyId = company.getId();
        UUID firmId = company.getAccountingFirm().getId();
        // NSU-RN-27: with the NSU on, one NSU cycle right now (outside any transaction) and the month's missing notes;
        // nothing missing = resolved, nothing queued. Without the service (tests built without it) = as before.
        NsuSyncNowService.Attempt attempt = nsuSyncNow == null ? null : nsuSyncNow.attempt(company);
        if (attempt != null && attempt.resolved()) {
            log.info("capture.priority.resolved.by.nsu company={} firm={} by={}", companyId, firmId, user.getId());
            return new SiegQueued(CapturePriorityResponseDTO.resolved(attempt.nsu(), attempt.month(), attempt.sides()), false);
        }
        // 5-8 and the INSERT: under the firm's named lock, in one transaction (CapturePriorityWriter)
        String scope = platform ? CapturePriorityRequest.SCOPE_PLATFORM : CapturePriorityRequest.SCOPE_FIRM;
        CapturePriorityWriter.Opened opened;
        try {
            opened = writer.open(companyId, firmId, user.getId(), scope, auditLogin(user), now());
        } catch (DataIntegrityViolationException e) {
            if (!DuplicateKeys.isDuplicateKey(e)) {
                throw e;
            }
            // two clicks at the same time without the lock: the other one opened it - answer with that one
            return new SiegQueued(withAttempt(response(repository.findByOpenKey(companyId.toString())
                    .orElseThrow(this::companyNotFound)), attempt), true);
        }
        if (opened.created()) {
            log.info("capture.priority.requested company={} firm={} by={} scope={}", companyId, firmId, user.getId(),
                    platform ? "platform" : "firm");
        }
        return new SiegQueued(withAttempt(response(opened.request()), attempt), !opened.created());
    }

    private static CapturePriorityResponseDTO withAttempt(CapturePriorityResponseDTO queued, NsuSyncNowService.Attempt attempt) {
        return attempt == null ? queued : queued.withNsu(attempt.reason(), attempt.nsu(), attempt.month(), attempt.sides());
    }

    /** "Sincronizar agora" with the NSU (NSU-RN-27); null = as before (tests built without it). */
    private NsuSyncNowService nsuSyncNow;
    /** Spec 2026-12-03: the other sources; null = only the SIEG (tests built without them). */
    private SyncNowDispatcher syncNowDispatcher;
    private CaptureSourceEligibility syncNowEligibility;

    @Autowired(required = false)
    public void setSyncNowAllSources(SyncNowDispatcher syncNowDispatcher, CaptureSourceEligibility syncNowEligibility) {
        this.syncNowDispatcher = syncNowDispatcher;
        this.syncNowEligibility = syncNowEligibility;
    }

    /** Spec 2026-12-04: the state portal line; null = none (tests built without it). */
    private StatePortalSyncNowLine statePortalLine;

    @Autowired(required = false)
    public void setStatePortalSyncNowLine(StatePortalSyncNowLine statePortalLine) {
        this.statePortalLine = statePortalLine;
    }

    @Autowired(required = false)
    public void setNsuSyncNow(NsuSyncNowService nsuSyncNow) {
        this.nsuSyncNow = nsuSyncNow;
    }

    /** 202 {requestId, status, position, estimatedAt}: a posição na fila de prioridade (0 = a próxima) e a estimativa. */
    CapturePriorityResponseDTO response(CapturePriorityRequest request) {
        List<CapturePriorityRequest> open = repository.findOpenOrdered();
        int position = 0;
        for (int i = 0; i < open.size(); i++) {
            if (open.get(i).getId().equals(request.getId())) {
                position = i;
                break;
            }
        }
        CaptureQueueClock queueClock = CaptureQueueClock.of(syncProperties.getCron(), now(), ZoneId.systemDefault());
        OffsetDateTime estimatedAt = queueClock == null ? null : offset(queueClock.afterRounds(
                CaptureQueueMath.roundsForPriorityPosition(position, syncProperties.getBatchSize(), properties.getSlotsPerTick())));
        return new CapturePriorityResponseDTO(request.getId(), request.getStatus().name(), position, estimatedAt);
    }

    // ------------------------------------------------------------------ the scheduler's side (FiscalXmlSyncScheduler)

    /**
     * No início da rodada: os abertos há mais de {@code expire-hours} viram EXPIRED; os de empresa que a rodada não
     * atende (escritório bloqueado, perdeu o direito) viram CANCELED (CP-RN-18). Devolve os que seguem abertos, do mais
     * antigo para o mais novo.
     */
    public List<CapturePriorityRequest> prepareTick(Set<UUID> servedCompanyIds) {
        List<CapturePriorityRequest> kept = new ArrayList<>();
        LocalDateTime now = now();
        LocalDateTime expireBefore = now.minusHours(properties.getExpireHours());
        for (CapturePriorityRequest request : repository.findOpenOrdered()) {
            if (request.getRequestedAt().isBefore(expireBefore)) {
                close(request, CapturePriorityStatus.EXPIRED, null);
            } else if (!servedCompanyIds.contains(request.getCompanyId())) {
                close(request, CapturePriorityStatus.CANCELED, null);
            } else {
                kept.add(request);
            }
        }
        return kept;
    }

    /** Vagas de prioridade desta rodada (CP-RN-15); com lote 1, alterna com a fila normal. */
    public int prioritySlots(int batchSize, int open) {
        if (!properties.isEnabled()) {
            return 0;
        }
        int slots = CaptureQueueMath.prioritySlots(batchSize, properties.getSlotsPerTick(), open, lastTickWasPriority.get());
        if (Math.max(1, batchSize) == 1 && open > 0) {
            lastTickWasPriority.set(slots > 0);
        }
        return slots;
    }

    public void reserved(CapturePriorityRequest request) {
        try {
            repository.markReserved(request.getId());
        } catch (RuntimeException e) {
            log.warn("capture.priority.reserve.failed company={} request={}: {}", request.getCompanyId(), request.getId(),
                    e.getClass().getSimpleName());
        }
    }

    /** A tentativa terminou (deu certo ou não): o pedido foi atendido e a empresa volta ao fim da fila normal. */
    public void served(CapturePriorityRequest request) {
        close(request, CapturePriorityStatus.SERVED, now());
    }

    private void close(CapturePriorityRequest request, CapturePriorityStatus status, LocalDateTime servedAt) {
        try {
            if (repository.close(request.getId(), status, servedAt) == 1) {
                log.info("capture.priority.served company={} request={} outcome={}", request.getCompanyId(), request.getId(), status);
            }
        } catch (RuntimeException e) {
            log.warn("capture.priority.close.failed company={} request={} outcome={}: {}", request.getCompanyId(),
                    request.getId(), status, e.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------ cleanup (CP-RN-20)

    @Scheduled(cron = "${taxify.capture-priority.purge-cron:0 45 3 * * *}", zone = "America/Recife")
    public void purgeTick() {
        if (!properties.isPurgeEnabled() || !purging.compareAndSet(false, true)) {
            return;
        }
        try {
            int removed = purge();
            if (removed > 0) {
                log.info("capture.priority.purged count={}", removed);
            }
        } catch (RuntimeException e) {
            log.warn("Capture priority purge failed - tried again on the next run: {}", SqlErrors.describe(e));
        } finally {
            purging.set(false);
        }
    }

    /** Apaga os pedidos fechados com requested_at de mais de {@code retention-days} dias. */
    public int purge() {
        return repository.deleteRequestedBefore(now().minusDays(properties.getRetentionDays()));
    }

    // ------------------------------------------------------------------ helpers

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    static OffsetDateTime offset(LocalDateTime recife) {
        return recife == null ? null : recife.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private static String auditLogin(User user) {
        String login = user.getLogin() == null ? "system" : user.getLogin();
        return login.length() > 50 ? login.substring(0, 50) : login;
    }

    private ResourceNotFoundException companyNotFound() {
        return new ResourceNotFoundException("error.Company.not.found", messageService.getMessage("error.Company.not.found"));
    }
}
