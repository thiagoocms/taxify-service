package br.com.cshub.taxify.service.platformplan;

import br.com.cshub.taxify.common.AbstractCrudService;
import br.com.cshub.taxify.common.ChangeStamps;
import br.com.cshub.taxify.common.ChangeStamps.Stamp;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms;
import br.com.cshub.taxify.domain.platformplan.PlatformPlan;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.dto.platformplan.PlanEventDTO;
import br.com.cshub.taxify.dto.platformplan.PlanFeatureDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanDetailDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanSummaryDTO;
import br.com.cshub.taxify.enumerated.PlanFeature;
import br.com.cshub.taxify.enumerated.PlanVersionStatus;
import br.com.cshub.taxify.enumerated.PlanVisibility;
import br.com.cshub.taxify.enumerated.PlatformPlanEventType;
import br.com.cshub.taxify.mapper.PlatformPlanMapper;
import br.com.cshub.taxify.repository.FirmPlanAssignmentRepository;
import br.com.cshub.taxify.repository.PlatformPlanEventRepository;
import br.com.cshub.taxify.repository.PlatformPlanFirmRepository;
import br.com.cshub.taxify.repository.PlatformPlanRepository;
import br.com.cshub.taxify.repository.PlatformPlanVersionRepository;
import br.com.cshub.taxify.validation.PlatformPlanValidation;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The Taxify plan catalog in the platform console (CC-RN-01, CC-RN-01a, CC-RN-01e), on the project's CRUD base: create
 * (with the v1 as an empty DRAFT), edit, the private firms, delete, the list, the detail and the history. Every action
 * writes its event in the same transaction. The plan's row is locked before any change ({@code SELECT ... FOR UPDATE}),
 * so two admins - on one instance or two - never lose one another's change. The versions are
 * {@link PlatformPlanVersionService}'s.
 */
@Service
public class PlatformPlanService extends AbstractCrudService<PlatformPlan, UUID, PlatformPlanDTO, Void> {

    static final int HISTORY_PAGE_SIZE = 20;
    static final int HISTORY_MAX_PAGE_SIZE = 100;

    private final PlatformPlanRepository planRepository;
    private final PlatformPlanVersionRepository versionRepository;
    private final PlatformPlanFirmRepository firmRepository;
    private final PlatformPlanEventRepository eventRepository;
    private final PlatformPlanMapper planMapper;
    private final PlatformPlanValidation planValidation;
    private final PlanEventRecorder events;
    private final ChangeStamps changeStamps;
    private final FirmPlanAssignmentRepository assignmentRepository;

    public PlatformPlanService(PlatformPlanRepository repository, PlatformPlanMapper mapper, PlatformPlanValidation validation,
                               MessageService messageService, PlatformPlanVersionRepository versionRepository,
                               PlatformPlanFirmRepository firmRepository, PlatformPlanEventRepository eventRepository,
                               PlanEventRecorder events, ChangeStamps changeStamps,
                               FirmPlanAssignmentRepository assignmentRepository) {
        super(repository, mapper, validation, messageService);
        setMessageNotFound(PlatformPlanValidation.NOT_FOUND);
        this.assignmentRepository = assignmentRepository;
        this.planRepository = repository;
        this.versionRepository = versionRepository;
        this.firmRepository = firmRepository;
        this.eventRepository = eventRepository;
        this.planMapper = mapper;
        this.planValidation = validation;
        this.events = events;
        this.changeStamps = changeStamps;
    }

    // ------------------------------------------------------------------ readings

    /** {@code GET /platform/plans}: three queries whatever the size of the catalog. */
    @Transactional(readOnly = true)
    public List<PlatformPlanSummaryDTO> list(Boolean active, PlanVisibility visibility) {
        List<PlatformPlan> plans = planRepository.findCatalog().stream()
                .filter(plan -> active == null || plan.isActive() == active)
                .filter(plan -> visibility == null || plan.getVisibility() == visibility)
                .toList();
        List<UUID> ids = plans.stream().map(PlatformPlan::getId).toList();
        Map<UUID, PlatformPlanVersion> published = new HashMap<>();
        Map<UUID, PlatformPlanVersion> drafts = new HashMap<>();
        if (!ids.isEmpty()) {
            for (PlatformPlanVersion version : versionRepository.findByPlansAndStatuses(ids,
                    EnumSet.of(PlanVersionStatus.PUBLISHED, PlanVersionStatus.DRAFT))) {
                (version.isPublished() ? published : drafts).put(version.getPlanId(), version);
            }
        }
        Map<UUID, Integer> privateFirms = firmRepository.countByPlan(ids);
        Map<UUID, Long> subscriptions = assignmentRepository.countCurrentByPlan(ids);
        return plans.stream()
                .map(plan -> planMapper.toSummary(plan, privateFirms.getOrDefault(plan.getId(), 0), published.get(plan.getId()),
                        drafts.get(plan.getId()), subscriptions.getOrDefault(plan.getId(), 0L)))
                .toList();
    }

    /** The plan, its private firms and every version, newest first. */
    @Transactional(readOnly = true)
    public PlatformPlanDetailDTO detail(UUID planId) {
        PlatformPlan plan = findCheckById(planId);
        return planMapper.toDetail(plan, firmRepository.firmsOf(planId), versionRepository.findByPlanIdOrderByNumberDesc(planId));
    }

    /** {@code GET /platform/plans/{id}/history}: newest first, 20 per page by default (100 at most). */
    @Transactional(readOnly = true)
    public Page<PlanEventDTO> history(UUID planId, int page, int size) {
        planValidation.checkExist(planId);
        int pageSize = size < 1 ? HISTORY_PAGE_SIZE : Math.min(size, HISTORY_MAX_PAGE_SIZE);
        return eventRepository.history(planId, PageRequest.of(Math.max(page, 0), pageSize)).map(planMapper::toEvent);
    }

    /** CC-RN-01a: the closed list of limits and modules, with the labels of the request's language. */
    public List<PlanFeatureDTO> features() {
        return Arrays.stream(PlanFeature.values())
                .map(feature -> new PlanFeatureDTO(feature.name(), messageService.getMessage("plan.feature." + feature.name()),
                        feature.kind()))
                .toList();
    }

    // ------------------------------------------------------------------ writes

    /**
     * {@code POST /platform/plans}: the plan and its v1 as an empty DRAFT. Two admins creating the same code at once:
     * the unique key holds, and the second one gets 409 {@code error.platform.plan.code.exists}.
     */
    @Transactional
    public PlatformPlanDetailDTO createPlan(PlatformPlanDTO body) {
        Stamp stamp = changeStamps.now();
        PlatformPlanDTO created;
        try {
            created = super.create(body);
            planRepository.flush();
        } catch (DataIntegrityViolationException e) {
            if (!DuplicateKeys.isDuplicateKey(e)) {
                throw e;
            }
            throw planValidation.codeExists();
        }
        PlatformPlan plan = planRepository.findById(created.id()).orElseThrow(planValidation::notFound);
        PlatformPlanVersion draft = versionRepository.save(PlatformPlanVersion.draft(plan.getId(), 1, PlanVersionTerms.EMPTY));
        Map<String, Object> after = plan.snapshot();
        after.put("version", draft.snapshot());
        events.plan(plan.getId(), PlatformPlanEventType.PLAN_CREATED, null, after, stamp, 0);
        return planMapper.toDetail(plan, List.of(), List.of(draft));
    }

    /**
     * {@code PUT /platform/plans/{id}}: name, description, order, visibility and active (the code never changes). One
     * event per kind of change: PLAN_UPDATED (name, description, order), VISIBILITY_CHANGED, ACTIVATED/DEACTIVATED.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformPlanDetailDTO updatePlan(UUID planId, PlatformPlanDTO body) {
        Stamp stamp = changeStamps.now();
        lockOrNotFound(planId);
        PlatformPlan plan = planRepository.findFirstByIdAndDeletedIsFalse(planId).orElseThrow(planValidation::notFound);
        Map<String, Object> before = plan.snapshot();
        super.update(planId, body);
        Map<String, Object> after = plan.snapshot();
        int order = 0;
        if (changed(before, after, "name", "description", "displayOrder")) {
            events.plan(planId, PlatformPlanEventType.PLAN_UPDATED, before, after, stamp, order++);
        }
        if (changed(before, after, "visibility")) {
            events.plan(planId, PlatformPlanEventType.VISIBILITY_CHANGED, before, after, stamp, order++);
        }
        if (changed(before, after, "active")) {
            events.plan(planId, plan.isActive() ? PlatformPlanEventType.ACTIVATED : PlatformPlanEventType.DEACTIVATED,
                    before, after, stamp, order);
        }
        return planMapper.toDetail(plan, firmRepository.firmsOf(planId), versionRepository.findByPlanIdOrderByNumberDesc(planId));
    }

    /** {@code PUT /platform/plans/{id}/firms}: the complete list; an unknown firm is 400 and nothing changes. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<UUID> replaceFirms(UUID planId, List<UUID> firmIds) {
        Stamp stamp = changeStamps.now();
        Set<UUID> wanted = planValidation.checkFirms(firmIds);
        lockOrNotFound(planId);
        List<UUID> before = firmRepository.firmsOf(planId);
        List<UUID> after = wanted.stream().sorted().toList();
        if (!before.equals(after)) {
            firmRepository.replace(planId, after);
            events.plan(planId, PlatformPlanEventType.PRIVATE_FIRMS_CHANGED, firms(before), firms(after), stamp, 0);
        }
        return after;
    }

    /** {@code DELETE /platform/plans/{id}}: soft delete; a plan with subscriptions is only taken off sale (409). */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deletePlan(UUID planId) {
        Stamp stamp = changeStamps.now();
        lockOrNotFound(planId);
        long subscriptions = subscriptionsOf(planId);
        if (subscriptions > 0) {
            throw planValidation.inUse(subscriptions);
        }
        PlatformPlan plan = findCheckById(planId);
        Map<String, Object> before = plan.snapshot();
        super.delete(planId);
        Map<String, Object> after = new LinkedHashMap<>(before);
        after.put("deleted", true);
        events.plan(planId, PlatformPlanEventType.PLAN_DELETED, before, after, stamp, 0);
    }

    /**
     * Subscriptions on the plan: its current firm assignments (spec 2026-11-29-vinculo-escritorio-plano, CT-VP-29). The
     * gateway's subscriptions (delivery 2) will point to an assignment, so this stays the count.
     */
    long subscriptionsOf(UUID planId) {
        return assignmentRepository.countCurrentByPlan(planId);
    }

    private void lockOrNotFound(UUID planId) {
        if (!planRepository.lock(planId)) {
            throw planValidation.notFound();
        }
    }

    private static boolean changed(Map<String, Object> before, Map<String, Object> after, String... fields) {
        return Arrays.stream(fields).anyMatch(field -> !Objects.equals(before.get(field), after.get(field)));
    }

    private static Map<String, Object> firms(List<UUID> ids) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("firmIds", ids.stream().map(UUID::toString).toList());
        return fields;
    }
}
