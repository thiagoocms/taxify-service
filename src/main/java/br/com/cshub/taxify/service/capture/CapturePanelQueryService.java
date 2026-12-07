package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.service.capture.nsu.NsuHealthService;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import br.com.cshub.taxify.service.capture.nsu.NsuPanelService;
import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.domain.capture.nsu.NsuFirstLoadEstimate;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules;
import br.com.cshub.taxify.domain.capture.CapturePriorityRequest;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.capture.CaptureCompanyDTO;
import br.com.cshub.taxify.dto.capture.CapturePanelResponseDTO;
import br.com.cshub.taxify.enumerated.CaptureChannel;
import br.com.cshub.taxify.enumerated.TaxpayerDocumentType;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureSituation;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.enumerated.NsuHealthReason;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.integration.sefaz.SefazDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CapturePanelRepository;
import br.com.cshub.taxify.repository.CapturePanelRepository.CertificateRow;
import br.com.cshub.taxify.repository.CapturePanelRepository.CompanyRow;
import br.com.cshub.taxify.repository.CapturePanelRepository.QueueRow;
import br.com.cshub.taxify.repository.CapturePanelRepository.StageRow;
import br.com.cshub.taxify.repository.CapturePriorityRequestRepository;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.DirectFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.Reason;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.SiegFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.StageFacts;
import br.com.cshub.taxify.service.capture.CaptureSituationRules.Verdict;
import br.com.cshub.taxify.service.firmaccess.FirmAccess;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.stateportal.StatePortalQueryService;
import br.com.cshub.taxify.enumerated.StatePortalChannelStatus;
import br.com.cshub.taxify.validation.CapturePanelValidation.Filter;
import br.com.cshub.taxify.validation.CapturePanelValidation.ItemType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.text.Collator;
import java.text.Normalizer;
import java.time.Instant;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * O painel da captura de XML (spec 2026-11-27): monta o resumo, a saúde da fila e a página de empresas com um número
 * fixo de consultas (CP-RN-14) - a projeção do escopo, o direito (2), a fila da plataforma, a situação dos escritórios,
 * os pedidos abertos, os certificados e as etapas; e, só para a página, a última nota por origem (2), a recuperação e
 * os nomes de quem pediu. A situação, o resumo, o filtro, a ordem e o corte da página são feitos em memória, pelas
 * regras puras de {@link CaptureSituationRules}.
 *
 * <p>Relógio de Recife (CP-RN-04). As horas que a captura direta e a auditoria gravam no fuso da JVM
 * ({@code sefaz_dist_control}, {@code nfse_adn_control}, {@code created_date} das notas, {@code valid_until}) são
 * convertidas para Recife antes de comparar ou mostrar. Nunca devolve CNPJ completo, {@code last_detail}, valores ou
 * chaves de acesso.
 */
@Service
public class CapturePanelQueryService {

    private static final Logger log = LoggerFactory.getLogger(CapturePanelQueryService.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter SHORT_DATE_TIME = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm");
    private static final int CERTIFICATE_WARNING_DAYS = 30;

    private final CapturePanelRepository panelRepository;
    private final CapturePriorityRequestRepository priorityRepository;
    private final CaptureEntitlement entitlement;
    private final FirmAccessService firmAccessService;
    private final CurrentUserService currentUserService;
    private final CapturePanelProperties panelProperties;
    private final CapturePriorityProperties priorityProperties;
    private final FiscalXmlSyncProperties syncProperties;
    private final SefazProperties sefazProperties;
    private final MessageService messageService;
    private final Clock clock;
    private final CapturePanelCompleteness completeness;
    private final StatePortalQueryService statePortal;

    public CapturePanelQueryService(CapturePanelRepository panelRepository, CapturePriorityRequestRepository priorityRepository,
                                    CaptureEntitlement entitlement, FirmAccessService firmAccessService,
                                    CurrentUserService currentUserService, CapturePanelProperties panelProperties,
                                    CapturePriorityProperties priorityProperties, FiscalXmlSyncProperties syncProperties,
                                    SefazProperties sefazProperties, MessageService messageService, Clock clock,
                                    CapturePanelCompleteness completeness, StatePortalQueryService statePortal) {
        this.panelRepository = panelRepository;
        this.priorityRepository = priorityRepository;
        this.entitlement = entitlement;
        this.firmAccessService = firmAccessService;
        this.currentUserService = currentUserService;
        this.panelProperties = panelProperties;
        this.priorityProperties = priorityProperties;
        this.syncProperties = syncProperties;
        this.sefazProperties = sefazProperties;
        this.messageService = messageService;
        this.clock = clock;
        this.completeness = completeness;
        this.statePortal = statePortal;
    }

    /** Quem consulta: o escritório (null = plataforma, todos), a carteira (null = sem) e se é a visão da plataforma. */
    record Scope(UUID firmId, UUID portfolioUserId, boolean platform, UUID viewerFirmId) {
    }

    // ------------------------------------------------------------------ entry points

    /** {@code GET /capture-panel}: o escritório do usuário logado; o perfil não ADMIN só vê a carteira (CP-RN-01). */
    public CapturePanelResponseDTO firmPanel(Filter filter) {
        return panel(firmScope(), filter, null);
    }

    public CaptureCompanyDTO firmDetail(UUID companyId) {
        return detail(firmScope(), companyId);
    }

    /** {@code GET /platform/capture-panel}: todas as empresas, ou as de {@code firmId} (CP-RN-02). */
    public CapturePanelResponseDTO platformPanel(Filter filter, UUID firmId) {
        Scope scope = platformScope(firmId);
        log.info("capture.panel.viewed scope=platform by={} firm={}", viewerId(), firmId == null ? "all" : firmId);
        return panel(scope, filter, null);
    }

    public CaptureCompanyDTO platformDetail(UUID companyId) {
        Scope scope = platformScope(null);
        CaptureCompanyDTO detail = detail(scope, companyId);
        log.info("capture.panel.viewed scope=platform by={} firm={}", viewerId(), detail.firmId());
        return detail;
    }

    /** 404 com a visão da plataforma desligada (TAXIFY_CAPTURE_PANEL_PLATFORM_ENABLED=false). */
    public void assertPlatformEnabled() {
        if (!panelProperties.isPlatformEnabled()) {
            throw new ResourceNotFoundException("error.generic.not.found", messageService.getMessage("error.generic.not.found"));
        }
    }

    private Scope firmScope() {
        User user = currentUserService.getCurrentUser().orElseThrow(this::forbidden);
        if (user.getAccountingFirm() == null || user.getAccountingFirm().getId() == null) {
            // a context without a firm is never "every company" (CP-RN-01, R-02)
            throw forbidden();
        }
        UUID firmId = user.getAccountingFirm().getId();
        return new Scope(firmId, user.getProfile() == UserProfileEnum.ADMIN ? null : user.getId(), false, firmId);
    }

    private Scope platformScope(UUID firmId) {
        assertPlatformEnabled();
        UUID viewerFirm = currentUserService.getCurrentUser().map(user -> user.getAccountingFirm() == null ? null
                : user.getAccountingFirm().getId()).orElse(null);
        return new Scope(firmId, null, true, viewerFirm);
    }

    private String viewerId() {
        return currentUserService.getCurrentUser().map(user -> String.valueOf(user.getId())).orElse("unknown");
    }

    // ------------------------------------------------------------------ the pipeline

    private CapturePanelResponseDTO panel(Scope scope, Filter filter, UUID onlyCompany) {
        Context context = context(scope, onlyCompany);
        List<Evaluated> inScope = context.evaluated.stream()
                .filter(item -> filter.includeInactive() || item.row.active())
                .toList();

        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (CaptureSituation situation : List.of(CaptureSituation.EM_DIA, CaptureSituation.PENDENTE, CaptureSituation.ATRASADA,
                CaptureSituation.COM_ERRO, CaptureSituation.NUNCA_TENTADA, CaptureSituation.NOT_CONFIGURED,
                CaptureSituation.NOT_APPLICABLE, CaptureSituation.INCOMPLETE_REGISTRATION,
                CaptureSituation.FORA_DO_PLANO, CaptureSituation.BLOQUEADA)) {
            byStatus.put(situation.name(), 0L);
        }
        LocalDateTime lastAttempt = null;
        int neverAttempted = 0;
        // CNC-RN-07: the same base as byStatus (after incluirInativas, before the situation, type and search filters)
        long missingCompanies = 0;
        long missingSefaz = 0;
        long missingAdn = 0;
        long missingCte = 0;
        for (Evaluated item : inScope) {
            byStatus.merge(item.overall.situation().name(), 1L, Long::sum);
            boolean sefazMissing = missingCertificate(item, CaptureChannel.SEFAZ);
            boolean adnMissing = missingCertificate(item, CaptureChannel.ADN);
            boolean cteMissing = missingCertificate(item, CaptureChannel.SEFAZ_CTE);
            missingSefaz += sefazMissing ? 1 : 0;
            missingAdn += adnMissing ? 1 : 0;
            missingCte += cteMissing ? 1 : 0;
            missingCompanies += sefazMissing || adnMissing || cteMissing ? 1 : 0;
            if (item.row.lastAttemptAt() != null && (lastAttempt == null || item.row.lastAttemptAt().isAfter(lastAttempt))) {
                lastAttempt = item.row.lastAttemptAt();
            }
            if (item.siegVerdict.situation() == CaptureSituation.NUNCA_TENTADA) {
                neverAttempted++;
            }
        }

        // spec 2026-11-30: the completeness cards, on the same base as the situation ones (null with the key off)
        Map<String, Long> completenessSummary = context.completenessLoaded == null ? null
                : CapturePanelCompleteness.summary(inScope.stream().map(Evaluated::completenessStatus).filter(Objects::nonNull).toList());
        Long statePortalStale = context.statePortal == null ? null : inScope.stream()
                .filter(item -> statePortalStatus(item, context) == StatePortalChannelStatus.STALE).count();

        CapturePanelResponseDTO.Queue queue = queueDto(context, scope, neverAttempted);
        logLate(context, scope, inScope, queue);
        List<Evaluated> filtered = inScope.stream().filter(item -> matches(item, filter, context)).sorted(order(filter)).toList();
        // long: a huge page number never overflows into a negative index
        int from = (int) Math.min(filtered.size(), (long) filter.page() * filter.size());
        int to = (int) Math.min(filtered.size(), (long) from + filter.size());
        List<Evaluated> page = filtered.subList(from, to);
        PageExtras extras = pageExtras(page, scope, false, context);
        List<CaptureCompanyDTO> content = page.stream().map(item -> toDto(item, context, scope, extras, false)).toList();
        int totalPages = (int) Math.ceil(filtered.size() / (double) filter.size());

        return new CapturePanelResponseDTO(
                new CapturePanelResponseDTO.Summary(byStatus,
                        new CapturePanelResponseDTO.MissingCertificate(missingCompanies, missingSefaz, missingAdn, missingCte), offset(lastAttempt),
                        completenessSummary, statePortalStale,
                        context.statePortal == null ? null : statePortal.collectorStatus(scope.firmId())),
                queue,
                new CapturePanelResponseDTO.Page(content, filtered.size(), totalPages, filter.page(), filter.size()),
                priorityProperties.isAllSourcesEnabled());
    }

    /** Spec 2026-12-02, section 9: one line per list request with the key on; only counts and ids. */
    private void logLate(Context context, Scope scope, List<Evaluated> inScope, CapturePanelResponseDTO.Queue queue) {
        if (!context.lateByCapture) {
            return;
        }
        long nsuBasis = 0;
        long periodBasis = 0;
        long lateNsu = 0;
        long errorNsu = 0;
        long latePeriod = 0;
        long lateCount = 0;
        for (Evaluated item : inScope) {
            if (item.basis == null) {
                continue;
            }
            nsuBasis += item.basis.isNsu() ? 1 : 0;
            periodBasis += item.basis.isNsu() ? 0 : 1;
            Reason reason = item.siegVerdict.reason();
            String key = reason == null ? "" : reason.key();
            boolean late = item.siegVerdict.situation() == CaptureSituation.ATRASADA;
            lateNsu += late && "capture.reason.nsu.stale".equals(key) ? 1 : 0;
            errorNsu += key.startsWith("capture.reason.nsu.") && item.siegVerdict.situation() == CaptureSituation.COM_ERRO ? 1 : 0;
            lateCount += late && key.startsWith("capture.reason.count.") ? 1 : 0;
            latePeriod += late && !item.basis.isNsu() && !key.startsWith("capture.reason.sieg.transient.") ? 1 : 0;
        }
        log.info("capture.panel.late firm={} nsuBasis={} periodBasis={} lateNsu={} errorNsu={} latePeriod={} lateCount={} limitMin={} slow={}",
                scope.firmId() == null ? "all" : scope.firmId(), nsuBasis, periodBasis, lateNsu, errorNsu, latePeriod, lateCount,
                context.periodLimitMinutes, queue.slow());
    }

    private CaptureCompanyDTO detail(Scope scope, UUID companyId) {
        Context context = context(scope, companyId);
        Evaluated item = context.evaluated.stream().filter(found -> found.row.companyId().equals(companyId)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("error.Company.not.found",
                        messageService.getMessage("error.Company.not.found")));
        Evaluated detailed = item.completeness() == null ? item
                : item.withCompleteness(completeness.withDetail(item.completeness(), companyId));
        return toDto(detailed, context, scope, pageExtras(List.of(detailed), scope, true, context), true);
    }

    /** Everything evaluated for the scope (fixed number of queries, see the class doc). */
    private Context context(Scope scope, UUID onlyCompany) {
        LocalDateTime now = LocalDateTime.now(clock);
        CaptureSituationRules.Clock rulesClock = new CaptureSituationRules.Clock(now, now.toLocalDate(),
                panelProperties.getSiegFreshHours(), panelProperties.getDirectFreshHours());

        // 1. the scope's projection
        List<CompanyRow> rows = panelRepository.companies(scope.firmId(), scope.portfolioUserId(), onlyCompany);
        // the entitlement on the schedulers' day (2 queries)
        Map<UUID, Set<PlanServiceEnum>> services = entitlement.currentServices(entitlement.schedulerToday());
        // 3. the platform's SIEG queue (light)
        List<QueueRow> queueRows = panelRepository.queue();
        // 2. each firm's access, once per firm (the RoutineGate rule)
        Set<UUID> firmIds = new HashSet<>();
        rows.forEach(row -> firmIds.add(row.firmId()));
        queueRows.forEach(row -> {
            if (row.firmId() != null) {
                firmIds.add(row.firmId());
            }
        });
        Map<UUID, FirmAccess> access = firmAccessService.accessOf(firmIds);
        Function<UUID, Boolean> allowed = firmId -> firmId != null && access.containsKey(firmId)
                && access.get(firmId).allowsAutomaticRoutines();

        // the queue as FiscalXmlSyncScheduler builds it: gate + SIEG entitlement, then queueOrder()
        List<QueueRow> eligible = queueRows.stream()
                .filter(row -> allowed.apply(row.firmId()))
                .filter(row -> CaptureEntitlement.sieg(services.get(row.companyId())))
                .sorted(queueOrder())
                .toList();
        List<CapturePriorityRequest> open = priorityRepository.findOpenOrdered();
        Map<UUID, Integer> priorityPosition = new HashMap<>();
        Map<UUID, CapturePriorityRequest> openByCompany = new HashMap<>();
        for (CapturePriorityRequest request : open) {
            if (!openByCompany.containsKey(request.getCompanyId())) {
                openByCompany.put(request.getCompanyId(), request);
                priorityPosition.put(request.getCompanyId(), priorityPosition.size());
            }
        }
        Map<UUID, Integer> normalPosition = new HashMap<>();
        for (QueueRow row : eligible) {
            if (!openByCompany.containsKey(row.companyId())) {
                normalPosition.put(row.companyId(), normalPosition.size());
            }
        }
        int batch = Math.max(1, syncProperties.getBatchSize());
        int configuredSlots = priorityProperties.isEnabled() ? priorityProperties.getSlotsPerTick() : 0;
        int slotsInUse = CaptureQueueMath.slotsInUse(batch, configuredSlots, openByCompany.size());
        CaptureQueueClock queueClock = CaptureQueueClock.of(syncProperties.getCron(), now, ZoneId.systemDefault());

        Context context = new Context(now, rulesClock, scope, eligible, openByCompany, priorityPosition, normalPosition, batch,
                configuredSlots, slotsInUse, queueClock, services);
        // spec 2026-12-02: the base of the SIEG "late" (the NSU health of the scope's firms, read once, before the evaluation)
        if (panelProperties.isLateByCaptureEnabled()) {
            Set<UUID> allowedFirms = new HashSet<>();
            rows.stream().map(CompanyRow::firmId).filter(allowed::apply).forEach(allowedFirms::add);
            loadCaptureBasis(context, allowedFirms);
        }
        // spec 2026-11-30: with the key on, the notes in Taxify of any origin (null = off, or the new queries failed: old rule)
        if (completeness.enabled()) {
            Set<UUID> rowFirms = new HashSet<>();
            rows.forEach(row -> rowFirms.add(row.firmId()));
            context.completenessLoaded = completeness.load(scope.firmId(), scope.portfolioUserId(), onlyCompany, rowFirms, now);
        }
        // spec 2026-12-04 (6.4): the state portal channel, of one firm only (never on the platform view)
        if (!scope.platform() && statePortal.channelShown(scope.firmId())) {
            context.statePortal = statePortal.channels(scope.firmId(), onlyCompany == null ? null : Set.of(onlyCompany));
        }

        // certificates of the root (own or head office) and the stages
        Map<UUID, Map<String, List<CertificateRow>>> certificatesByFirmRoot = new HashMap<>();
        Map<UUID, CertificateRow> ownCertificate = new HashMap<>();
        for (CertificateRow certificate : panelRepository.certificates(scope.firmId())) {
            ownCertificate.put(certificate.companyId(), certificate);
            String cnpj = cnpj(certificate.document());
            if (cnpj != null && certificate.firmId() != null) {
                certificatesByFirmRoot.computeIfAbsent(certificate.firmId(), key -> new HashMap<>())
                        .computeIfAbsent(cnpj.substring(0, 8), key -> new ArrayList<>()).add(certificate);
            }
        }
        Map<UUID, Map<CaptureStage, StageFacts>> stagesByCompany = new HashMap<>();
        for (StageRow stage : panelRepository.stages(scope.firmId())) {
            StageFacts facts = stageFacts(stage);
            if (facts != null) {
                stagesByCompany.computeIfAbsent(stage.companyId(), key -> new EnumMap<>(CaptureStage.class)).put(facts.stage(), facts);
            }
        }

        for (CompanyRow row : rows) {
            context.evaluated.add(evaluate(row, context, allowed.apply(row.firmId()),
                    stagesByCompany.getOrDefault(row.companyId(), Map.of()),
                    certificateOf(row, ownCertificate, certificatesByFirmRoot)));
        }
        return context;
    }

    /**
     * ATR-RN-01/08: the firms' NSU modes and health, one read for the whole request. A failure leaves them null: every company
     * falls back to the period basis (the old behaviour: may warn too much, never hides a delay).
     */
    private void loadCaptureBasis(Context context, Set<UUID> firms) {
        context.lateByCapture = true;
        context.periodLimitMinutes = periodLimitMinutes(context);
        if (nsuModeService == null || nsuHealthService == null || firms.isEmpty()) {
            return;
        }
        try {
            Map<UUID, NsuModeService.Mode> modes = nsuModeService.modes(firms);
            context.nsuHealth = modes.isEmpty() ? Map.of() : nsuHealthService.evaluateFirms(modes.keySet());
            context.nsuModes = modes;
            context.sentinelCount = nsuModeService.sentinelCountEnabled();
        } catch (RuntimeException e) {
            context.nsuModes = null;
            context.nsuHealth = null;
            log.warn("capture.panel.late.nsu.unavailable error={}", e.getClass().getSimpleName());
        }
    }

    /**
     * ATR-RN-05: the period basis' limit - the larger of the SIEG meta and the theoretical lap plus the margin. Without the
     * queue's clock, the meta alone.
     */
    private long periodLimitMinutes(Context context) {
        long meta = panelProperties.getSiegFreshHours() * 60L;
        long lap = theoreticalLapMinutes(context);
        return Math.max(meta, Math.ceilDiv(lap * Math.max(100, panelProperties.getSiegLapFactorPercent()), 100L));
    }

    /** The theoretical lap of the SIEG queue in minutes (CP-RN-12); 0 without the queue's clock. */
    private static long theoreticalLapMinutes(Context context) {
        return context.queueClock == null ? 0
                : CaptureQueueMath.theoreticalLapRounds(context.eligible.size(), context.batch, context.slotsInUse)
                * context.queueClock.intervalMinutes();
    }

    /** ATR-RN-01 to 04: the basis of the company's SIEG "late"; null with the key off (the old rule). */
    private CaptureSituationRules.CaptureBasis basisOf(CompanyRow row, Context context) {
        if (!context.lateByCapture) {
            return null;
        }
        NsuModeService.Mode mode = context.nsuModes == null || row.firmId() == null ? null : context.nsuModes.get(row.firmId());
        NsuHealthService.FirmHealth health = context.nsuHealth == null || row.firmId() == null ? null
                : context.nsuHealth.get(row.firmId());
        boolean nsuFlow = mode != null && mode != NsuModeService.Mode.PERIOD && health != null && health.stream() != null
                && health.stream().firstLoadDoneAt() != null;
        if (!nsuFlow) {
            return CaptureSituationRules.CaptureBasis.period(context.periodLimitMinutes);
        }
        List<NsuHealthReason> reasons = health.health().reasons();
        CaptureSituationRules.CaptureBasis.NsuProblem problem = nsuProblem(reasons);
        boolean countExpected = mode == NsuModeService.Mode.PARALLEL || context.sentinelCount;
        return CaptureSituationRules.CaptureBasis.nsu(problem, health.stream().consecutiveFailures(),
                utcToRecife(health.lastUpToDateAt()), countExpected, panelProperties.getSiegCountMaxHours());
    }

    /** ATR-RN-02: (a) key problems, (b) failures in a row, (c) stale; the ATTENTION levels and the gap do not count. */
    private static CaptureSituationRules.CaptureBasis.NsuProblem nsuProblem(List<NsuHealthReason> reasons) {
        if (reasons.contains(NsuHealthReason.CREDENTIAL_MISSING) || reasons.contains(NsuHealthReason.PROVIDER_AUTH_FAILED)) {
            return CaptureSituationRules.CaptureBasis.NsuProblem.CREDENTIAL;
        }
        if (reasons.contains(NsuHealthReason.FAILING_CRITICAL)) {
            return CaptureSituationRules.CaptureBasis.NsuProblem.FAILING;
        }
        return reasons.contains(NsuHealthReason.STALE_CRITICAL) ? CaptureSituationRules.CaptureBasis.NsuProblem.STALE
                : CaptureSituationRules.CaptureBasis.NsuProblem.NONE;
    }

    /** CompanyCertificateService#resolve: the company's own certificate, else one of the same CNPJ root in the firm. */
    private CertificateRow certificateOf(CompanyRow row, Map<UUID, CertificateRow> own,
                                         Map<UUID, Map<String, List<CertificateRow>>> byFirmRoot) {
        CertificateRow mine = own.get(row.companyId());
        if (mine != null) {
            return mine;
        }
        String cnpj = cnpj(row.document());
        if (cnpj == null) {
            return null;
        }
        List<CertificateRow> sameRoot = byFirmRoot.getOrDefault(row.firmId(), Map.of()).getOrDefault(cnpj.substring(0, 8), List.of());
        LocalDateTime now = LocalDateTime.now();
        return sameRoot.stream()
                .filter(certificate -> certificate.validUntil() != null)
                .max(Comparator.comparing((CertificateRow certificate) -> certificate.validUntil().isAfter(now))
                        .thenComparing(CertificateRow::validUntil))
                .orElse(null);
    }

    private Evaluated evaluate(CompanyRow row, Context context, boolean firmAllowed, Map<CaptureStage, StageFacts> stages,
                               CertificateRow certificate) {
        Set<PlanServiceEnum> services = context.services.get(row.companyId());
        boolean hasSubscription = services != null;
        Integer position = context.openByCompany.containsKey(row.companyId())
                ? context.priorityPosition.get(row.companyId())
                : context.normalPosition.get(row.companyId());
        // a side is verified only once a sync wrote its window (the received side of a row only seeded has no check)
        LocalDateTime receivedCheckedAt = row.windowFrom() == null ? null : row.receivedCheckedAt();

        // CMP-RN-11: with the completeness on, the notes of the side in Taxify (any origin) replace "imported by SIEG"
        CapturePanelCompleteness.Evaluation complete = completenessOf(row, context, services, certificate);
        YearMonth month = YearMonth.from(context.rulesClock.today());
        int receivedDone = presentOr(complete, CaptureCompletenessRules.Side.RECEIVED, month, row.receivedImported());
        Integer issuedDone = presentOr(complete, CaptureCompletenessRules.Side.ISSUED, month, row.issuedImported());
        SiegFacts sieg = new SiegFacts(firmAllowed, CaptureEntitlement.sieg(services), hasSubscription, row.lastAttemptAt(),
                row.receivedTotalSieg(), receivedDone, receivedCheckedAt, row.issuedTotalSieg(), issuedDone,
                row.issuedCheckedAt(), row.receivedEventsOn(), row.issuedEventsOn(), row.serviceInvoicesOn(),
                row.receivedPrevMonth(), row.receivedPrevTotalSieg(),
                previousDone(complete, CaptureCompletenessRules.Side.RECEIVED, row.receivedPrevMonth(), row.receivedPrevImported()),
                row.issuedPrevMonth(), row.issuedPrevTotalSieg(),
                previousDone(complete, CaptureCompletenessRules.Side.ISSUED, row.issuedPrevMonth(), row.issuedPrevImported()),
                stages, position);

        String cnpj = cnpj(row.document());
        boolean ufMissing = SefazDistClient.ufCode(row.uf()) == null;
        boolean individual = TaxpayerDocumentType.bySize(DocumentNumbers.onlyDigits(row.document())) == TaxpayerDocumentType.CPF;
        LocalDate certificateUntil = certificate == null ? null : jvmToRecife(certificate.validUntil()).toLocalDate();
        DirectFacts sefaz = new DirectFacts(CaptureChannel.SEFAZ, firmAllowed, CaptureEntitlement.sefaz(services), hasSubscription,
                ufMissing, !ufMissing && sefazProperties.coversUf(row.uf()), cnpj == null, certificate != null, certificateUntil,
                row.sefazRow(), jvmToRecife(row.sefazLastRunAt()), row.sefazLastStatus(), stages.get(CaptureStage.SEFAZ_DIST), individual);
        DirectFacts adn = new DirectFacts(CaptureChannel.ADN, firmAllowed, CaptureEntitlement.adn(services), hasSubscription,
                false, true, cnpj == null, certificate != null, certificateUntil,
                row.adnRow(), jvmToRecife(row.adnLastRunAt()), row.adnLastStatus(), stages.get(CaptureStage.NFSE_ADN), individual);

        // CTD-RN-21: the CT-e channel - same certificate and UF as the NF-e; its times are kept in UTC
        DirectFacts cte = new DirectFacts(CaptureChannel.SEFAZ_CTE, firmAllowed, CaptureEntitlement.sefaz(services),
                hasSubscription, ufMissing, !ufMissing && sefazProperties.coversUf(row.uf()), cnpj == null, certificate != null,
                certificateUntil, row.cteRow(), utcToRecife(row.cteLastRunAt()), row.cteLastStatus(),
                stages.get(CaptureStage.SEFAZ_CTE_DIST), individual);

        LocalDateTime estimate = estimate(row.companyId(), context);
        CaptureSituationRules.CaptureBasis basis = basisOf(row, context);
        Verdict siegVerdict = CaptureSituationRules.sieg(sieg, context.rulesClock, transientTolerance(context), estimate, basis);
        Verdict sefazVerdict = CaptureSituationRules.direct(sefaz, context.rulesClock);
        Verdict adnVerdict = CaptureSituationRules.direct(adn, context.rulesClock);
        Verdict cteVerdict = CaptureSituationRules.cte(cte, cteEnabled(), context.rulesClock);
        Verdict overall = CaptureSituationRules.company(firmAllowed, siegVerdict, sefazVerdict, adnVerdict, cteVerdict);
        return new Evaluated(row, sieg, sefaz, adn, cte, siegVerdict, sefazVerdict, adnVerdict, cteVerdict, overall, stages,
                certificate, position, estimate, normalize(row.name()), context.openByCompany.get(row.companyId()), complete, basis);
    }

    /** The completeness of the company (null with the key off or after a failure of the new queries). */
    private CapturePanelCompleteness.Evaluation completenessOf(CompanyRow row, Context context, Set<PlanServiceEnum> services,
                                                               CertificateRow certificate) {
        if (context.completenessLoaded == null) {
            return null;
        }
        try {
            return completeness.evaluate(context.completenessLoaded, row, new CapturePanelCompleteness.Channels(
                    CaptureEntitlement.sieg(services), CaptureEntitlement.sefaz(services), certificate != null, cteEnabled()),
                    context.now);
        } catch (RuntimeException e) {
            // one company's unexpected failure never reaches the panel: its situation keeps the old rule
            log.warn("capture.panel.completeness.failed company={} error={}", row.companyId(), e.getClass().getSimpleName());
            return null;
        }
    }

    private static int presentOr(CapturePanelCompleteness.Evaluation complete, CaptureCompletenessRules.Side side, YearMonth month,
                                 int imported) {
        Integer present = CapturePanelCompleteness.present(complete, side, month);
        return present == null ? imported : present;
    }

    private static Integer presentOr(CapturePanelCompleteness.Evaluation complete, CaptureCompletenessRules.Side side, YearMonth month,
                                     Integer imported) {
        Integer present = CapturePanelCompleteness.present(complete, side, month);
        return present == null ? imported : present;
    }

    /** The closed month's notes in Taxify, only for the month the situation looks at (CP-RN-22). */
    private static Integer previousDone(CapturePanelCompleteness.Evaluation complete, CaptureCompletenessRules.Side side,
                                        String previousMonth, Integer imported) {
        if (previousMonth == null || previousMonth.isBlank()) {
            return imported;
        }
        Integer present = CapturePanelCompleteness.present(complete, side, YearMonth.parse(previousMonth.strip()));
        return present == null ? imported : present;
    }

    /**
     * When a transient SIEG failure stops being a warning (TAXIFY_CAPTURE_PANEL_TRANSIENT_*). The hours window is never
     * shorter than {@code maxFailures} real laps of the queue (a company is tried once per lap, ~30 h in production): the
     * stage only turns COM_ERRO after N whole laps with nothing but transient failures.
     */
    private CaptureSituationRules.TransientTolerance transientTolerance(Context context) {
        return CaptureSituationRules.TransientTolerance.forQueue(panelProperties.getTransientMaxFailures(),
                panelProperties.getTransientMaxHours(), lapMinutes(context));
    }

    /**
     * The queue's lap in minutes: the larger of the theoretical one (eligible companies, batch, priority slots) and the
     * observed one (age of the oldest last attempt, as the queue block reports) - 429s stretch the real lap. 0 = unknown.
     */
    private static long lapMinutes(Context context) {
        if (context.lapMinutes < 0) {
            context.lapMinutes = computeLapMinutes(context);
        }
        return context.lapMinutes;
    }

    private static long computeLapMinutes(Context context) {
        long theoretical = theoreticalLapMinutes(context);
        LocalDateTime oldest = context.eligible.stream().map(QueueRow::lastAttemptAt).filter(Objects::nonNull)
                .min(Comparator.naturalOrder()).orElse(null);
        long observed = oldest == null ? 0 : Duration.between(oldest, context.now).toMinutes();
        return Math.max(theoretical, observed);
    }

    /** CP-RN-12: próxima execução + floor(posição / vagas) × intervalo (a posição da API, que começa em 0). */
    private LocalDateTime estimate(UUID companyId, Context context) {
        if (context.queueClock == null) {
            return null;
        }
        Integer priority = context.openByCompany.containsKey(companyId) ? context.priorityPosition.get(companyId) : null;
        if (priority != null) {
            return context.queueClock.afterRounds(CaptureQueueMath.roundsForPriorityPosition(priority, context.batch,
                    Math.max(1, context.configuredSlots)));
        }
        Integer normal = context.normalPosition.get(companyId);
        if (normal == null) {
            return null;
        }
        return context.queueClock.afterRounds(CaptureQueueMath.roundsForNormalPosition(normal, context.batch, context.slotsInUse));
    }

    /** FiscalXmlSyncScheduler#queueOrder over the light rows. */
    static Comparator<QueueRow> queueOrder() {
        return Comparator.comparing(QueueRow::lastAttemptAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(QueueRow::verifiedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(row -> row.controlId() == null ? "" : row.controlId().toString())
                .thenComparing(row -> row.companyId() == null ? "" : row.companyId().toString());
    }

    // ------------------------------------------------------------------ filter and order (CP-RN-13, CP-RN-14)

    private boolean matches(Evaluated item, Filter filter, Context context) {
        if (filter.missingCertificate() && !(filter.channel() == null
                ? missingCertificate(item, CaptureChannel.SEFAZ) || missingCertificate(item, CaptureChannel.ADN)
                || missingCertificate(item, CaptureChannel.SEFAZ_CTE)
                : missingCertificate(item, filter.channel()))) {
            return false;
        }
        if (!filter.situations().isEmpty()) {
            CaptureSituation situation = filter.channel() == null ? item.overall.situation() : switch (filter.channel()) {
                case SIEG -> item.siegVerdict.situation();
                case SEFAZ -> item.sefazVerdict.situation();
                case ADN -> item.adnVerdict.situation();
                case SEFAZ_CTE -> item.cteVerdict.situation();
                // spec 2026-12-04: the state portal has its own statuses; the validation refuses situacao with it
                case STATE_PORTAL -> item.overall.situation();
            };
            if (!filter.situations().contains(situation)) {
                return false;
            }
        }
        if (filter.type() != null && !matchesType(item, filter.type(), context)) {
            return false;
        }
        // spec 2026-11-30: ignored with the key off
        if (context.completenessLoaded != null && !filter.completeness().isEmpty()
                && !filter.completeness().contains(item.completenessStatus())) {
            return false;
        }
        if (filter.search() != null && !item.normalizedName.contains(normalize(filter.search()))) {
            return false;
        }
        // spec 2026-12-04: ignored with the import off
        if (context.statePortal != null && !filter.statePortalStatuses().isEmpty()
                && !filter.statePortalStatuses().contains(statePortalStatus(item, context))) {
            return false;
        }
        return true;
    }

    private static StatePortalChannelStatus statePortalStatus(Evaluated item, Context context) {
        StatePortalQueryService.ChannelView view = context.statePortal == null ? null : context.statePortal.get(item.row.companyId());
        return view == null ? null : view.status();
    }

    private static CaptureCompanyDTO.StatePortal statePortalDto(Evaluated item, Context context) {
        StatePortalQueryService.ChannelView view = context.statePortal == null ? null : context.statePortal.get(item.row.companyId());
        return view == null ? null : new CaptureCompanyDTO.StatePortal(view.status().name(), view.reason(), view.providerKey(),
                view.mode(), view.coveredUntil(), view.daysWithoutImport());
    }

    /** SEFAZ, ADN or SEFAZ_CTE without the A1 of the company or of the head office (CNC-RN-07, 08; CTD-RN-21); SIEG never. */
    private static boolean missingCertificate(Evaluated item, CaptureChannel channel) {
        Verdict verdict = switch (channel) {
            case SIEG -> null;
            case SEFAZ -> item.sefazVerdict;
            case ADN -> item.adnVerdict;
            case SEFAZ_CTE -> item.cteVerdict;
            case STATE_PORTAL -> null;
        };
        return verdict != null && verdict.situation() == CaptureSituation.NOT_CONFIGURED;
    }

    private static boolean matchesType(Evaluated item, ItemType type, Context context) {
        return switch (type) {
            case NFE_RECEBIDAS -> CaptureSituationRules.sideNeedsAttention(item.siegFacts, false, context.rulesClock, item.basis);
            case NFE_EMITIDAS -> CaptureSituationRules.sideNeedsAttention(item.siegFacts, true, context.rulesClock, item.basis);
            case EVENTOS -> CaptureSituationRules.eventsNeedAttention(item.siegFacts, context.rulesClock, item.basis);
            case NFSE -> CaptureSituationRules.serviceInvoicesNeedAttention(item.siegFacts, item.adnVerdict, context.rulesClock, item.basis);
        };
    }

    private static Comparator<Evaluated> order(Filter filter) {
        Collator collator = Collator.getInstance(Locale.forLanguageTag("pt-BR"));
        collator.setStrength(Collator.PRIMARY);
        Comparator<Evaluated> byName = Comparator.comparing((Evaluated item) -> item.row.name() == null ? "" : item.row.name(), collator)
                .thenComparing(item -> item.row.companyId().toString());
        return switch (filter.sort()) {
            case NAME -> byName;
            case NEXT_ATTEMPT -> Comparator.comparing((Evaluated item) -> item.estimate, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(byName);
            case STATUS -> Comparator.comparing((Evaluated item) -> item.overall.situation().severity(), Comparator.reverseOrder())
                    .thenComparing(item -> item.row.lastAttemptAt(), Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparing(byName);
        };
    }

    /** Minúsculas e sem acento: "Têxtil" casa com "textil" (CP-RN-13). */
    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ page extras (step 4)

    record PageExtras(Map<UUID, Map<String, LocalDateTime>> invoices, Map<UUID, Map<String, LocalDateTime>> serviceInvoices,
                      Map<UUID, Map<String, LocalDateTime>> transportDocuments,
                      Map<UUID, Set<YearMonth>> recoveries, Map<String, String> userNames,
                      Map<UUID, NsuModeService.Mode> nsuModes, Map<UUID, CaptureStreamRepository.Stream> nsuStreams,
                      Map<UUID, NsuHealthService.FirmHealth> nsuHealth,
                      boolean detail) {
    }

    /** CTD-RN-02: the CT-e switch; absent (tests built without it) = on, the default. */
    private SefazCteProperties cteProperties;

    @Autowired(required = false)
    public void setCteProperties(SefazCteProperties cteProperties) {
        this.cteProperties = cteProperties;
    }

    private boolean cteEnabled() {
        return cteProperties == null || cteProperties.isEnabled();
    }

    /** The NSU of the page's firms (one query each, captura SIEG por NSU); empty without the NSU service. */
    private NsuModeService nsuModeService;
    private CaptureStreamRepository nsuStreamRepository;
    private NsuPanelService nsuPanelService;
    private NsuHealthService nsuHealthService;

    @Autowired(required = false)
    public void setNsu(NsuModeService nsuModeService, CaptureStreamRepository nsuStreamRepository, NsuPanelService nsuPanelService,
                       NsuHealthService nsuHealthService) {
        this.nsuHealthService = nsuHealthService;
        this.nsuModeService = nsuModeService;
        this.nsuStreamRepository = nsuStreamRepository;
        this.nsuPanelService = nsuPanelService;
    }

    /** @param detail the detail's extras too (last note per source, recovery) - the list only needs the requesters' names */
    private PageExtras pageExtras(List<Evaluated> page, Scope scope, boolean detail, Context context) {
        List<UUID> ids = detail ? page.stream().map(item -> item.row.companyId()).toList() : List.of();
        Map<UUID, Map<String, LocalDateTime>> invoices = new HashMap<>();
        Map<UUID, Map<String, LocalDateTime>> serviceInvoices = new HashMap<>();
        Map<UUID, Map<String, LocalDateTime>> transportDocuments = new HashMap<>();
        for (var note : panelRepository.lastDocuments(ids)) {
            (note.service() ? serviceInvoices : invoices).computeIfAbsent(note.companyId(), key -> new HashMap<>())
                    .merge(note.source(), note.at(), CapturePanelQueryService::later);
            if (note.cte() && note.sourceKey() != null) {
                transportDocuments.computeIfAbsent(note.companyId(), key -> new HashMap<>())
                        .merge(note.sourceKey(), note.at(), CapturePanelQueryService::later);
            }
        }
        Map<UUID, Set<YearMonth>> recoveries = new HashMap<>();
        for (var task : panelRepository.openRecoveries(ids)) {
            if (task.periodStart() != null) {
                recoveries.computeIfAbsent(task.companyId(), key -> new TreeSet<>()).add(YearMonth.from(task.periodStart()));
            }
        }
        // "Pedido por {nome}" only for the same firm (CP-RN-19); the platform's own requests show "pela CS Hub"
        Map<String, String> names = new HashMap<>();
        if (!scope.platform() && scope.viewerFirmId() != null) {
            Set<String> requesters = new HashSet<>();
            for (Evaluated item : page) {
                CapturePriorityRequest request = item.request();
                if (request != null && !request.isFromPlatform()) {
                    requesters.add(request.getRequestedBy());
                }
            }
            for (Object[] row : panelRepository.userNames(requesters, scope.viewerFirmId())) {
                names.put((String) row[0], (String) row[1]);
            }
        }
        Map<UUID, NsuModeService.Mode> nsuModes = new HashMap<>();
        Map<UUID, CaptureStreamRepository.Stream> nsuStreams = new HashMap<>();
        Map<UUID, NsuHealthService.FirmHealth> nsuHealth = new HashMap<>();
        Set<UUID> firms = new HashSet<>();
        page.forEach(item -> {
            if (item.row.firmId() != null) {
                firms.add(item.row.firmId());
            }
        });
        if (nsuModeService != null && !firms.isEmpty()) {
            try {
                // the key on: the modes and the health were read once for the request, not again for the page; if that read failed,
                // the block reads them the old way
                boolean shared = context.lateByCapture && context.nsuModes != null && context.nsuHealth != null;
                nsuModes.putAll(shared ? onlyFirms(context.nsuModes, firms) : nsuModeService.modes(firms));
                if (!nsuModes.isEmpty()) {
                    for (CaptureStreamRepository.Stream stream : nsuStreamRepository.findFirmStreams(nsuModes.keySet(), "SIEG", "NSU")) {
                        nsuStreams.put(UUID.fromString(stream.scopeId()), stream);
                    }
                    if (shared) {
                        nsuHealth.putAll(onlyFirms(context.nsuHealth, firms));
                    } else if (nsuHealthService != null) {
                        // the key off, or the shared read failed (ATR-RN-08): the old read, so the NSU block keeps its health
                        nsuHealth.putAll(nsuHealthService.evaluateFirms(nsuModes.keySet()));
                    }
                }
            } catch (RuntimeException e) {
                // the NSU block is additive: the panel never fails because of it
                log.warn("capture.panel.nsu.unavailable error={}", SqlErrors.describe(e));
            }
        }
        return new PageExtras(invoices, serviceInvoices, transportDocuments, recoveries, names, nsuModes, nsuStreams, nsuHealth,
                detail);
    }

    private static <V> Map<UUID, V> onlyFirms(Map<UUID, V> all, Set<UUID> firms) {
        Map<UUID, V> picked = new HashMap<>();
        all.forEach((firmId, value) -> {
            if (firms.contains(firmId)) {
                picked.put(firmId, value);
            }
        });
        return picked;
    }

    private static LocalDateTime later(LocalDateTime a, LocalDateTime b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAfter(b) ? a : b;
    }

    // ------------------------------------------------------------------ DTOs

    private CaptureCompanyDTO toDto(Evaluated item, Context context, Scope scope, PageExtras extras, boolean withDetail) {
        CompanyRow row = item.row;
        CaptureCompanyDTO.Channels channels = new CaptureCompanyDTO.Channels(siegDto(item, context, scope, extras),
                directDto(item.sefazVerdict, item.sefazFacts, item.certificate, row, offset(jvmToRecife(row.sefazLastRunAt())),
                        row.sefazLastStatus(), offset(jvmToRecife(row.sefazNextQueryAt())), context),
                directDto(item.adnVerdict, item.adnFacts, item.certificate, row, offset(jvmToRecife(row.adnLastRunAt())),
                        row.adnLastStatus(), offset(jvmToRecife(row.adnNextQueryAt())), context),
                directDto(item.cteVerdict, item.cteFacts, item.certificate, row, offset(row.cteLastRunAt()), row.cteLastStatus(),
                        offset(row.cteNextQueryAt()), context), statePortalDto(item, context));
        String statusReason = text(item.overall.reason());
        return new CaptureCompanyDTO(row.companyId(), row.name(), establishment(row.document()), row.active(),
                scope.platform() ? row.firmId() : null, scope.platform() ? row.firmName() : null,
                item.overall.situation().name(), statusReason, channels, lastFailureDto(item, statusReason, context),
                withDetail ? stagesDto(item) : null, withDetail ? lastDocuments(item, extras) : null,
                withDetail ? recoveringMonths(item, extras) : null, withDetail ? memoryDto(item, extras, scope) : null,
                completenessDto(item, withDetail));
    }

    private CaptureCompanyDTO.Completeness completenessDto(Evaluated item, boolean withDetail) {
        if (item.completeness() == null) {
            return null;
        }
        try {
            return completeness.dto(item.completeness(), withDetail);
        } catch (RuntimeException e) {
            log.warn("capture.panel.completeness.failed company={} error={}", item.row.companyId(), e.getClass().getSimpleName());
            return null;
        }
    }

    private CaptureCompanyDTO.Sieg siegDto(Evaluated item, Context context, Scope scope, PageExtras extras) {
        CompanyRow row = item.row;
        SiegFacts facts = item.siegFacts;
        YearMonth current = YearMonth.from(context.rulesClock.today());
        CapturePanelCompleteness.Evaluation complete = item.completeness();
        CaptureCompanyDTO.Side received = side(row.receivedImported(), row.receivedTotalSieg(), row.windowFrom(), row.windowTo(),
                facts.receivedCheckedAt(), row.receivedPrevMonth(), row.receivedPrevImported(), row.receivedPrevTotalSieg(),
                "received", current, row.receivedStoredAnySource(),
                presentOf(complete, CaptureCompletenessRules.Side.RECEIVED, facts.receivedCheckedAt(), row.receivedPrevMonth(), extras));
        CaptureCompanyDTO.Side issued = row.issuedCheckedAt() == null && row.issuedTotalSieg() == null ? null
                : side(row.issuedImported() == null ? 0 : row.issuedImported(), row.issuedTotalSieg(), row.windowFrom(),
                row.windowTo(), row.issuedCheckedAt(), row.issuedPrevMonth(), row.issuedPrevImported(), row.issuedPrevTotalSieg(),
                "issued", current, row.issuedStoredAnySource(),
                presentOf(complete, CaptureCompletenessRules.Side.ISSUED, row.issuedCheckedAt(), row.issuedPrevMonth(), extras));
        CapturePriorityRequest request = item.request();
        CaptureCompanyDTO.Priority priority = null;
        if (request != null) {
            Integer position = context.priorityPosition.get(row.companyId());
            String name = scope.platform() || request.isFromPlatform() ? null : extras.userNames().get(request.getRequestedBy());
            priority = new CaptureCompanyDTO.Priority(request.getId(), request.getStatus().name(), offset(request.getRequestedAt()),
                    name, request.isFromPlatform(), position == null ? 0 : position,
                    scope.platform() ? null : offset(item.estimate), requestedByLabel(request, scope, extras));
        }
        // the platform sees the position only; the firm's ADMIN, the position and the estimate (CP-RN-12)
        OffsetDateTime estimate = scope.platform() ? null : offset(item.estimate);
        NsuModeService.Mode mode = row.firmId() == null ? null : extras.nsuModes().get(row.firmId());
        return new CaptureCompanyDTO.Sieg(item.siegVerdict.situation().name(), text(item.siegVerdict.reason()),
                offset(row.lastAttemptAt()), offset(facts.verifiedAt()), item.position, estimate, received, issued,
                new CaptureCompanyDTO.EventsCheckedOn(row.receivedEventsOn(), row.issuedEventsOn()), row.serviceInvoicesOn(),
                priority, mode == null ? NsuModeService.Mode.PERIOD.name() : mode.name(), nsuDto(row, mode, extras),
                freshnessDto(item, context));
    }

    /** ATR-RN-04/05 (null with the key off): the basis, its limit, the age of the SIEG total's check and the informative text. */
    private CaptureCompanyDTO.Freshness freshnessDto(Evaluated item, Context context) {
        CaptureSituationRules.CaptureBasis basis = item.basis;
        if (basis == null) {
            return null;
        }
        LocalDateTime verifiedAt = item.siegFacts.verifiedAt();
        Integer countedAgo = verifiedAt == null ? null
                : (int) Math.min(Integer.MAX_VALUE, Math.max(0, Duration.between(verifiedAt, context.now).toHours()));
        Duration limit = basis.verificationLimit(panelProperties.getSiegFreshHours());
        Integer limitHours = limit == null ? null : (int) Math.ceilDiv(limit.toMinutes(), 60L);
        return new CaptureCompanyDTO.Freshness(basis.kind().name(), limitHours, countedAgo, freshnessInfo(basis, countedAgo));
    }

    /** Informative only (never changes the situation): with the NSU, how old the total is, or that it was never checked. */
    private String freshnessInfo(CaptureSituationRules.CaptureBasis basis, Integer countedAgo) {
        if (!basis.isNsu()) {
            return null;
        }
        return countedAgo == null ? message("capture.reason.count.never") : message("capture.freshness.nsu", String.valueOf(countedAgo));
    }

    /** The NSU block of the SIEG channel: the firm's stream (lag, last success, gap) and, in the detail, the parallel. */
    private NsuDTOs.PanelNsu nsuDto(CompanyRow row, NsuModeService.Mode mode, PageExtras extras) {
        if (mode == null || mode == NsuModeService.Mode.PERIOD) {
            return null;
        }
        CaptureStreamRepository.Stream stream = extras.nsuStreams().get(row.firmId());
        Long lag = stream == null || stream.cursor() == null || stream.providerLast() == null ? null
                : Math.max(0, stream.providerLast() - stream.cursor());
        OffsetDateTime lastSuccess = stream == null || stream.lastSuccessAt() == null ? null
                : offset(stream.lastSuccessAt());
        NsuDTOs.Gap gap = stream == null || stream.gapFrom() == null ? null : new NsuDTOs.Gap(stream.gapFrom(), stream.gapTo());
        NsuDTOs.Parallel parallel = null;
        if (extras.detail() && mode == NsuModeService.Mode.PARALLEL && nsuPanelService != null) {
            try {
                parallel = nsuPanelService.parallelOf(row.firmId(), row.companyId());
            } catch (RuntimeException e) {
                log.warn("capture.panel.nsu.parallel.unavailable company={} error={}", row.companyId(), SqlErrors.describe(e));
            }
        }
        NsuHealthService.FirmHealth health = extras.nsuHealth().get(row.firmId());
        return new NsuDTOs.PanelNsu(lag, lastSuccess, gap, parallel, firstLoad(stream, lag),
                health == null ? null : health.health().level().name(),
                health == null ? List.of() : health.health().reasons().stream().map(Enum::name).toList(),
                health == null ? 0 : health.readFailuresOpen(), healthMessage(health));
    }

    /** N2-RN-27/38: while the stream never got up to date, what is left and when it should end (null = not measured). */
    private NsuDTOs.FirstLoad firstLoad(CaptureStreamRepository.Stream stream, Long lag) {
        if (stream == null || stream.firstLoadDoneAt() != null || lag == null) {
            return null;
        }
        return new NsuDTOs.FirstLoad(lag, offset(NsuFirstLoadEstimate.estimatedEnd(clock.instant(), lag, stream.lastCycleNsus(),
                stream.lastCycleMs())));
    }

    /** What the completeness knows of one side (CMP-RN-11): the notes of the month and of the closed month; all null with it off. */
    private record SidePresent(Integer present, Integer previousPresent, Integer siegDelivered) {
    }

    private SidePresent presentOf(CapturePanelCompleteness.Evaluation complete, CaptureCompletenessRules.Side side,
                                  LocalDateTime checkedAt, String prevMonth, PageExtras extras) {
        if (complete == null) {
            return null;
        }
        YearMonth month = checkedAt == null ? complete.facts().current() : YearMonth.from(checkedAt);
        YearMonth previous = prevMonth == null || prevMonth.isBlank() ? null : YearMonth.parse(prevMonth.strip());
        return new SidePresent(CapturePanelCompleteness.present(complete, side, month),
                previous == null ? null : CapturePanelCompleteness.present(complete, side, previous),
                extras.detail() ? CapturePanelCompleteness.siegDelivered(complete, side, month) : null);
    }

    private CaptureCompanyDTO.Side side(int imported, Integer totalSieg, LocalDate from, LocalDate to, LocalDateTime checkedAt,
                                        String prevMonth, Integer prevImported, Integer prevTotal, String sideKey, YearMonth current,
                                        Integer storedAnySource, SidePresent complete) {
        // CMP-RN-11: the notes in Taxify of any origin make "missing"; the old column is the same number (obsolete)
        Integer present = complete == null ? null : complete.present();
        if (present != null) {
            storedAnySource = present;
        }
        String month = checkedAt == null ? (from == null ? null : YearMonth.from(from).toString()) : YearMonth.from(checkedAt).toString();
        Integer missing = totalSieg == null || checkedAt == null ? null
                : Math.max(0, totalSieg - (present == null ? imported : present));
        // "vindas do SIEG / total do SIEG" make the situation; the notes from any source go next to them (2026-11-27)
        String memory = checkedAt == null || from == null || to == null ? null
                : message(storedAnySource == null ? "capture.memory.side" : "capture.memory.side.stored", String.valueOf(imported),
                from.format(DATE), to.format(DATE), totalSieg == null ? "?" : String.valueOf(totalSieg), checkedAt.format(DATE_TIME),
                storedAnySource == null ? "" : String.valueOf(storedAnySource));
        CaptureCompanyDTO.PreviousMonth previous = null;
        if (prevMonth != null && !prevMonth.isBlank()) {
            YearMonth closed = YearMonth.parse(prevMonth.strip());
            // shown until the next turn of the month (CP-RN-22)
            if (closed.isBefore(current)) {
                Integer prevPresent = complete == null ? null : complete.previousPresent();
                int prevDone = prevPresent != null ? prevPresent : prevImported == null ? 0 : prevImported;
                int prevMissing = prevTotal == null ? 0 : Math.max(0, prevTotal - prevDone);
                previous = new CaptureCompanyDTO.PreviousMonth(closed.toString(), prevImported, prevTotal, prevMissing,
                        message("capture.memory.previous." + sideKey, monthLabel(closed),
                                String.valueOf(prevDone), String.valueOf(prevTotal == null ? 0 : prevTotal)), prevPresent);
            }
        }
        return new CaptureCompanyDTO.Side(imported, totalSieg, from, to, offset(checkedAt), month, missing, previous, memory,
                storedAnySource, present, complete == null ? null : complete.siegDelivered());
    }

    private CaptureCompanyDTO.Direct directDto(Verdict verdict, DirectFacts facts, CertificateRow certificate, CompanyRow row,
                                               OffsetDateTime lastRunAt, String lastStatus, OffsetDateTime nextQueryAt, Context context) {
        if (verdict.situation() == CaptureSituation.FORA_DO_PLANO && !facts.planHasService()) {
            return new CaptureCompanyDTO.Direct(verdict.situation().name(), text(verdict.reason()), null, null, null, null, null, null);
        }
        CaptureCompanyDTO.Certificate certificateDto;
        if (certificate == null) {
            certificateDto = new CaptureCompanyDTO.Certificate(false, false, null, false, false, null);
        } else {
            LocalDate until = facts.certificateValidUntil();
            boolean expired = until != null && until.isBefore(context.rulesClock.today());
            boolean expiringSoon = CaptureSituationRules.expiresSoon(until, context.rulesClock.today(), CERTIFICATE_WARNING_DAYS);
            String warning = expiringSoon ? message("capture.certificate.expires.soon", until.format(DATE)) : null;
            certificateDto = new CaptureCompanyDTO.Certificate(true, !certificate.companyId().equals(row.companyId()), until,
                    expired, expiringSoon, warning);
        }
        CaptureFailureCode code = verdict.situation() == CaptureSituation.COM_ERRO ? verdict.failureCode() : null;
        return new CaptureCompanyDTO.Direct(verdict.situation().name(), text(verdict.reason()), lastRunAt,
                lastStatus, nextQueryAt, certificateDto, code == null ? null : code.name(),
                code == null ? null : text(verdict.reason()));
    }

    private CaptureCompanyDTO.LastFailure lastFailureDto(Evaluated item, String statusReason, Context context) {
        StageFacts stage = CaptureSituationRules.lastFailure(stagesForLastFailure(item));
        if (stage == null) {
            return null;
        }
        String message = failureText(stage, item);
        return new CaptureCompanyDTO.LastFailure(stage.stage().name(), offset(stage.lastFailureAt()),
                stage.failureCode() == null ? null : stage.failureCode().name(), stage.providerStatus(),
                message, !stage.failure(), stage.consecutiveFailures(), offset(stage.lastSuccessAt()), stageMemory(stage),
                // the open failure that is already the company's statusReason: the screen shows it once; a tolerated
                // transient SIEG failure is already the channel's warning, never a red line of its own
                stage.failure() && ((message != null && message.equals(statusReason))
                        || CaptureSituationRules.toleratedTransient(stage, transientTolerance(context), context.now)));
    }

    /**
     * CNC-RN-06: without the open SEFAZ_DIST / NFSE_ADN failure of a channel not configured or whose certificate arrived
     * after it (CNC-RN-05); the stage list of the detail still has it.
     */
    private static Map<CaptureStage, StageFacts> stagesForLastFailure(Evaluated item) {
        boolean hideSefaz = CaptureSituationRules.hidesOpenStageFailure(item.sefazVerdict);
        boolean hideAdn = CaptureSituationRules.hidesOpenStageFailure(item.adnVerdict);
        boolean hideCte = CaptureSituationRules.hidesOpenStageFailure(item.cteVerdict);
        if (!hideSefaz && !hideAdn && !hideCte) {
            return item.stages;
        }
        Map<CaptureStage, StageFacts> kept = new EnumMap<>(CaptureStage.class);
        item.stages.forEach((stage, facts) -> {
            boolean hidden = facts != null && facts.failure()
                    && ((hideSefaz && stage == CaptureStage.SEFAZ_DIST) || (hideAdn && stage == CaptureStage.NFSE_ADN)
                    || (hideCte && stage == CaptureStage.SEFAZ_CTE_DIST));
            if (!hidden) {
                kept.put(stage, facts);
            }
        });
        return kept;
    }

    /** The failure's message with the certificate's validity (CERT_EXPIRED) - the same text as the channel's. */
    private String failureText(StageFacts stage, Evaluated item) {
        if (stage.failureCode() == null) {
            return null;
        }
        LocalDate until = item.sefazFacts == null ? null : item.sefazFacts.certificateValidUntil();
        return text(CaptureSituationRules.failureReason(stage, until));
    }

    /** "Falhou N vezes seguidas; último sucesso em ..." / "... sem sucesso registrado" / "última falha em ... (resolvida)". */
    private String stageMemory(StageFacts facts) {
        if (facts.failure()) {
            if (facts.consecutiveFailures() <= 1) {
                return null;
            }
            return facts.lastSuccessAt() == null
                    ? message("capture.memory.failures.in.a.row.never.succeeded", String.valueOf(facts.consecutiveFailures()))
                    : message("capture.memory.failures.in.a.row", String.valueOf(facts.consecutiveFailures()),
                    facts.lastSuccessAt().format(DATE_TIME));
        }
        return facts.lastFailureAt() == null ? null
                : message("capture.memory.failure.resolved", facts.lastFailureAt().format(SHORT_DATE_TIME));
    }

    private List<CaptureCompanyDTO.Stage> stagesDto(Evaluated item) {
        List<CaptureCompanyDTO.Stage> stages = new ArrayList<>();
        for (CaptureStage stage : CaptureStage.values()) {
            StageFacts facts = item.stages.get(stage);
            if (facts == null) {
                continue;
            }
            String failureMessage = failureText(facts, item);
            String warningMessage = facts.warningCode() == null ? null
                    : message(facts.warningCode().messageKey(), facts.warningCount() == null ? "" : String.valueOf(facts.warningCount()));
            String memory = stageMemory(facts);
            stages.add(new CaptureCompanyDTO.Stage(stage.name(), facts.failure() ? "FAILURE" : "SUCCESS", offset(facts.outcomeAt()),
                    offset(facts.lastSuccessAt()), offset(facts.lastFailureAt()),
                    facts.failureCode() == null ? null : facts.failureCode().name(), facts.providerStatus(), failureMessage,
                    !facts.failure(), facts.consecutiveFailures(), facts.warningCode() == null ? null : facts.warningCode().name(),
                    facts.warningCount(), warningMessage, memory));
        }
        return stages;
    }

    private CaptureCompanyDTO.LastDocuments lastDocuments(Evaluated item, PageExtras extras) {
        UUID companyId = item.row.companyId();
        Map<String, LocalDateTime> invoices = extras.invoices().getOrDefault(companyId, Map.of());
        Map<String, LocalDateTime> services = extras.serviceInvoices().getOrDefault(companyId, Map.of());
        Map<String, LocalDateTime> transport = extras.transportDocuments().getOrDefault(companyId, Map.of());
        return new CaptureCompanyDTO.LastDocuments(
                new CaptureCompanyDTO.Nfe(offset(jvmToRecife(invoices.get("SIEG"))), offset(jvmToRecife(invoices.get("SEFAZ_DIST"))),
                        offset(jvmToRecife(invoices.get("UPLOAD")))),
                new CaptureCompanyDTO.Nfse(offset(jvmToRecife(services.get("SIEG"))), offset(jvmToRecife(services.get("ADN"))),
                        offset(jvmToRecife(services.get("UPLOAD")))),
                new CaptureCompanyDTO.Cte(offset(jvmToRecife(transport.get(DocumentSourceKey.SIEG.value()))),
                        offset(jvmToRecife(transport.get(DocumentSourceKey.SEFAZ_DFE.value()))),
                        offset(jvmToRecife(transport.get(DocumentSourceKey.UPLOAD.value())))));
    }

    private static List<String> recoveringMonths(Evaluated item, PageExtras extras) {
        return extras.recoveries().getOrDefault(item.row.companyId(), Set.of()).stream().map(YearMonth::toString).toList();
    }

    private CaptureCompanyDTO.Memory memoryDto(Evaluated item, PageExtras extras, Scope scope) {
        List<String> months = recoveringMonths(item, extras);
        String recovery = months.isEmpty() ? null : message("capture.memory.recovering", joinWithAnd(months));
        String queue = item.position == null ? null : item.estimate == null || scope.platform()
                ? message("capture.memory.queue.no.estimate", String.valueOf(item.position + 1))
                : message("capture.memory.queue", String.valueOf(item.position + 1), item.estimate.format(SHORT_DATE_TIME));
        String verification = item.siegFacts.receivedCheckedAt() == null || item.row.issuedCheckedAt() == null ? null
                : message("capture.memory.verification", item.siegFacts.receivedCheckedAt().format(SHORT_DATE_TIME),
                item.row.issuedCheckedAt().format(SHORT_DATE_TIME));
        return new CaptureCompanyDTO.Memory(queue, verification, recovery);
    }

    private String joinWithAnd(List<String> values) {
        if (values.size() == 1) {
            return values.getFirst();
        }
        return String.join(", ", values.subList(0, values.size() - 1)) + " " + message("capture.memory.and") + " " + values.getLast();
    }

    private String requestedByLabel(CapturePriorityRequest request, Scope scope, PageExtras extras) {
        String at = request.getRequestedAt() == null ? "" : request.getRequestedAt().format(HOUR);
        if (request.isFromPlatform()) {
            return message("capture.priority.by.platform", at);
        }
        if (scope.platform()) {
            return message("capture.priority.by.firm", at);
        }
        String name = extras.userNames().get(request.getRequestedBy());
        return name == null ? message("capture.priority.by.firm", at) : message("capture.priority.by.user", name, at);
    }

    private CapturePanelResponseDTO.Queue queueDto(Context context, Scope scope, int neverAttemptedInScope) {
        LocalDateTime newest = null;
        LocalDateTime oldest = null;
        for (QueueRow row : context.eligible) {
            LocalDateTime attempt = row.lastAttemptAt();
            if (attempt == null) {
                continue;
            }
            if (newest == null || attempt.isAfter(newest)) {
                newest = attempt;
            }
            if (oldest == null || attempt.isBefore(oldest)) {
                oldest = attempt;
            }
        }
        String health;
        LocalDateTime stalledSince = null;
        if (!syncProperties.isEnabled()) {
            health = "DISABLED";
        } else if (newest == null) {
            health = context.eligible.isEmpty() ? "RUNNING" : "STALLED";
        } else if (Duration.between(newest, context.now).toMinutes() >= panelProperties.getStalledMinutes()) {
            health = "STALLED";
            stalledSince = newest;
        } else {
            health = "RUNNING";
        }
        Long observed = oldest == null ? null : Duration.between(oldest, context.now).toMinutes();
        Long theoretical = context.queueClock == null ? null : theoreticalLapMinutes(context);
        long metaMinutes = panelProperties.getSiegFreshHours() * 60L;
        // ATR-RN-06: slow when the lap is above the meta and the queue runs (STALLED and DISABLED win); null with the key off
        Boolean slow = !context.lateByCapture ? null : "RUNNING".equals(health) && theoretical != null && theoretical > metaMinutes;
        String slowMessage = !Boolean.TRUE.equals(slow) ? null : scope.platform()
                ? message("capture.queue.slow", String.valueOf(Math.ceilDiv(theoretical, 60L)), String.valueOf(panelProperties.getSiegFreshHours()))
                : message("capture.queue.slow.firm", String.valueOf(panelProperties.getSiegFreshHours()));
        if (!scope.platform()) {
            // CP-RN-12: the firm's ADMIN sees only the state (running, stalled, off) - no platform-wide numbers or times
            stalledSince = null;
            observed = null;
            theoretical = null;
        }
        return new CapturePanelResponseDTO.Queue(health, offset(stalledSince), observed, neverAttemptedInScope, theoretical,
                context.queueClock == null ? null : offset(context.queueClock.nextTick()),
                context.queueClock == null ? null : context.queueClock.intervalMinutes(), context.batch, context.slotsInUse,
                scope.platform() ? context.openByCompany.size() : null, slow, slowMessage);
    }

    // ------------------------------------------------------------------ helpers

    private static StageFacts stageFacts(StageRow row) {
        CaptureStage stage;
        try {
            stage = CaptureStage.valueOf(row.stage());
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
        return new StageFacts(stage, "FAILURE".equals(row.lastOutcome()), row.lastOutcomeAt(), row.lastSuccessAt(),
                row.lastFailureAt(), CaptureFailureCode.parse(row.failureCode()),
                CaptureFailureClassifier.providerStatus(row.providerStatus()), CaptureFailureCode.parse(row.warningCode()),
                row.warningCount(), row.consecutiveFailures());
    }

    /** Only-digits CNPJ (14), or null. */
    static String cnpj(String document) {
        String digits = DocumentNumbers.onlyDigits(document);
        return digits != null && digits.length() == 14 ? digits : null;
    }

    /** O número do estabelecimento ({@code 0001}) - nunca o CNPJ inteiro. */
    static String establishment(String document) {
        String cnpj = cnpj(document);
        return cnpj == null ? null : cnpj.substring(8, 12);
    }

    /** Uma hora gravada no fuso da JVM (LocalDateTime.now() da captura direta, auditoria) em horário de Recife. */
    static LocalDateTime jvmToRecife(LocalDateTime jvm) {
        return jvmToRecife(jvm, ZoneId.systemDefault());
    }

    /** The same, for a time kept in {@code zone} (UTC in the container). */
    static LocalDateTime jvmToRecife(LocalDateTime jvm, ZoneId zone) {
        return jvm == null ? null : jvm.atZone(zone).withZoneSameInstant(ClockConfig.RECIFE).toLocalDateTime();
    }

    /** An instant of {@code sefaz_cte_dist_control} (UTC, CTD-RN-17) as the local time of Recife the rules compare. */
    static LocalDateTime utcToRecife(Instant utc) {
        return utc == null ? null : LocalDateTime.ofInstant(utc, ClockConfig.RECIFE);
    }

    static OffsetDateTime offset(LocalDateTime recife) {
        return recife == null ? null : recife.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    /**
     * An instant of {@code capture_stream} (kept in UTC, NSU-RN-19) shown like every other time of the panel: the same
     * instant with the offset of Recife.
     */
    static OffsetDateTime offset(Instant instant) {
        return instant == null ? null : instant.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private String text(Reason reason) {
        if (reason == null) {
            return null;
        }
        String[] args = new String[reason.args().length];
        for (int i = 0; i < args.length; i++) {
            Object arg = reason.args()[i];
            args[i] = arg == null ? "" : arg instanceof LocalDate date ? date.format(DATE)
                    : arg instanceof LocalDateTime dateTime ? dateTime.format(SHORT_DATE_TIME)
                    : arg instanceof YearMonth month ? monthLabel(month) : String.valueOf(arg);
        }
        return message(reason.key(), args);
    }

    /** N2-RN-38: the text of the key problems (missing, refused, changed); null when the stream has none of them. */
    private String healthMessage(NsuHealthService.FirmHealth health) {
        if (health == null) {
            return null;
        }
        for (NsuHealthReason reason : List.of(NsuHealthReason.CREDENTIAL_MISSING, NsuHealthReason.PROVIDER_AUTH_FAILED,
                NsuHealthReason.CREDENTIAL_CHANGED)) {
            if (health.health().reasons().contains(reason)) {
                return message("capture.nsu.health." + reason.name());
            }
        }
        return null;
    }

    /** "nov/2026". */
    private String monthLabel(YearMonth month) {
        return message("capture.month." + month.getMonthValue()) + "/" + month.getYear();
    }

    private String message(String key, String... args) {
        return args.length == 0 ? messageService.getMessage(key) : messageService.getMessage(key, args);
    }

    private ForbiddenException forbidden() {
        return new ForbiddenException("error.access.denied", messageService.getMessage("error.access.denied"));
    }

    // ------------------------------------------------------------------ internal state

    private static final class Context {
        final LocalDateTime now;
        final CaptureSituationRules.Clock rulesClock;
        final Scope scope;
        final List<QueueRow> eligible;
        final Map<UUID, CapturePriorityRequest> openByCompany;
        final Map<UUID, Integer> priorityPosition;
        final Map<UUID, Integer> normalPosition;
        final int batch;
        final int configuredSlots;
        final int slotsInUse;
        final CaptureQueueClock queueClock;
        long lapMinutes = -1;
        /** ATR: the key is on; the NSU modes and health of the scope's firms (null = not read or unavailable: period basis). */
        boolean lateByCapture;
        Map<UUID, NsuModeService.Mode> nsuModes;
        Map<UUID, NsuHealthService.FirmHealth> nsuHealth;
        boolean sentinelCount;
        long periodLimitMinutes;
        final Map<UUID, Set<PlanServiceEnum>> services;
        final List<Evaluated> evaluated = new ArrayList<>();
        /** The completeness data of the scope; null when off or when its queries failed. */
        CapturePanelCompleteness.Loaded completenessLoaded;
        /** Spec 2026-12-04: the state portal channel per company; null when the import is off for the firm or platform view. */
        Map<UUID, StatePortalQueryService.ChannelView> statePortal;

        Context(LocalDateTime now, CaptureSituationRules.Clock rulesClock, Scope scope, List<QueueRow> eligible,
                Map<UUID, CapturePriorityRequest> openByCompany, Map<UUID, Integer> priorityPosition,
                Map<UUID, Integer> normalPosition, int batch, int configuredSlots, int slotsInUse, CaptureQueueClock queueClock,
                Map<UUID, Set<PlanServiceEnum>> services) {
            this.now = now;
            this.rulesClock = rulesClock;
            this.scope = scope;
            this.eligible = eligible;
            this.openByCompany = openByCompany;
            this.priorityPosition = priorityPosition;
            this.normalPosition = normalPosition;
            this.batch = batch;
            this.configuredSlots = configuredSlots;
            this.slotsInUse = slotsInUse;
            this.queueClock = queueClock;
            this.services = services;
        }
    }

    private record Evaluated(CompanyRow row, SiegFacts siegFacts, DirectFacts sefazFacts, DirectFacts adnFacts,
                             DirectFacts cteFacts, Verdict siegVerdict, Verdict sefazVerdict, Verdict adnVerdict,
                             Verdict cteVerdict, Verdict overall,
                             Map<CaptureStage, StageFacts> stages, CertificateRow certificate, Integer position,
                             LocalDateTime estimate, String normalizedName, CapturePriorityRequest priorityRequest,
                             CapturePanelCompleteness.Evaluation completeness, CaptureSituationRules.CaptureBasis basis) {

        CaptureCompletenessRules.Status completenessStatus() {
            return completeness == null ? null : completeness.result().status();
        }

        Evaluated withCompleteness(CapturePanelCompleteness.Evaluation other) {
            return new Evaluated(row, siegFacts, sefazFacts, adnFacts, cteFacts, siegVerdict, sefazVerdict, adnVerdict, cteVerdict,
                    overall, stages, certificate, position, estimate, normalizedName, priorityRequest, other, basis);
        }

        CaptureSituation siegSituation() {
            return siegVerdict.situation();
        }

        Verdict sieg() {
            return siegVerdict;
        }

        CapturePriorityRequest request() {
            return priorityRequest;
        }
    }
}
