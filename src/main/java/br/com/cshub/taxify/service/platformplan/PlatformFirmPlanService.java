package br.com.cshub.taxify.service.platformplan;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.firmaccess.FirmSubscription;
import br.com.cshub.taxify.domain.platformplan.FirmPlanAssignment;
import br.com.cshub.taxify.domain.platformplan.PlanAssignmentCalculator;
import br.com.cshub.taxify.domain.platformplan.PlanAssignmentQuote;
import br.com.cshub.taxify.domain.platformplan.PlanAssignmentRefusal;
import br.com.cshub.taxify.domain.platformplan.PlanQuoteCalculator;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.domain.platformplan.PlatformPlan;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.platformplan.FirmPlanDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentChangeDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentEndDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentQuoteDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentRequestDTO;
import br.com.cshub.taxify.enumerated.FirmEventType;
import br.com.cshub.taxify.enumerated.PlanAssignmentEndReason;
import br.com.cshub.taxify.enumerated.PlanVersionStatus;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.mapper.PlanAssignmentMapper;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.BillingContactRequestRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FirmPlanAssignmentRepository;
import br.com.cshub.taxify.repository.FirmSubscriptionRepository;
import br.com.cshub.taxify.repository.PlatformPlanFirmRepository;
import br.com.cshub.taxify.repository.PlatformPlanRepository;
import br.com.cshub.taxify.repository.PlatformPlanVersionRepository;
import br.com.cshub.taxify.repository.UserRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccess;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.FirmEventService;
import br.com.cshub.taxify.validation.PlatformFirmPlanValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The plan of a firm in the platform console (spec 2026-11-29-vinculo-escritorio-plano): reading, history, quote,
 * assignment or change, end, and the effect of the access actions (release with a plan, convert-to-trial, cancel).
 * <ul>
 *   <li>The amounts are calculated by the Taxify ({@link PlanAssignmentCalculator}, the showcase's calculation), never
 *       typed; the assignment keeps the snapshot of the version (VP-RN-05).</li>
 *   <li>Two instances (VP-RN-19): every write starts with the firm's lock ({@code SELECT ... FOR UPDATE}, at most 5 s,
 *       then 409 {@code error.plan.limit.busy}) and the firm's subscription for update, reads the current assignment
 *       under it and checks {@code expectedCurrentAssignmentId}. The unique key on {@code current_firm_id} is the last
 *       defense: its violation is 409 {@code stale}.</li>
 *   <li>The log has ids and counts only - never an amount, CNPJ, name or the note; the trail
 *       ({@code firm_subscription_events}) has before, after, reason and author (VP-RN-18).</li>
 * </ul>
 */
@Service
public class PlatformFirmPlanService {

    private static final Logger log = LoggerFactory.getLogger(PlatformFirmPlanService.class);
    static final int LOCK_WAIT_SECONDS = 5;
    static final int HISTORY_PAGE_SIZE = 20;
    static final int HISTORY_MAX_PAGE_SIZE = 100;
    private static final int ACTOR_MAX = 50;
    private static final String FIRM_NOT_FOUND = "error.accountingFirm.not.found";
    private static final String REQUEST_NOTE = "plan.assignment.contact.request.note";

    private final AccountingFirmRepository firmRepository;
    private final FirmSubscriptionRepository subscriptionRepository;
    private final FirmPlanAssignmentRepository assignmentRepository;
    private final PlatformPlanRepository planRepository;
    private final PlatformPlanVersionRepository versionRepository;
    private final PlatformPlanFirmRepository planFirmRepository;
    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;
    private final BillingContactRequestRepository contactRequestRepository;
    private final FirmAccessService accessService;
    private final FirmEventService eventService;
    private final CurrentUserService currentUserService;
    private final SaasProperties properties;
    private final PlanAssignmentTexts texts;
    private final PlanAssignmentMapper mapper;
    private final PlatformFirmPlanValidation validation;
    private final MessageService messageService;

    public PlatformFirmPlanService(AccountingFirmRepository firmRepository, FirmSubscriptionRepository subscriptionRepository,
                                   FirmPlanAssignmentRepository assignmentRepository, PlatformPlanRepository planRepository,
                                   PlatformPlanVersionRepository versionRepository, PlatformPlanFirmRepository planFirmRepository,
                                   CompanyRepository companyRepository, UserRepository userRepository,
                                   BillingContactRequestRepository contactRequestRepository, FirmAccessService accessService,
                                   FirmEventService eventService, CurrentUserService currentUserService,
                                   SaasProperties properties, PlanAssignmentTexts texts, PlanAssignmentMapper mapper,
                                   PlatformFirmPlanValidation validation, MessageService messageService) {
        this.firmRepository = firmRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.assignmentRepository = assignmentRepository;
        this.planRepository = planRepository;
        this.versionRepository = versionRepository;
        this.planFirmRepository = planFirmRepository;
        this.companyRepository = companyRepository;
        this.userRepository = userRepository;
        this.contactRequestRepository = contactRequestRepository;
        this.accessService = accessService;
        this.eventService = eventService;
        this.currentUserService = currentUserService;
        this.properties = properties;
        this.texts = texts;
        this.mapper = mapper;
        this.validation = validation;
        this.messageService = messageService;
    }

    /** A plan on sale for the firm and its published version (VP-RN-03). */
    private record Offer(PlatformPlan plan, PlatformPlanVersion version) {
    }

    /** What was written: the new current assignment and the one it replaced (null on the first). */
    public record Written(FirmPlanAssignment current, FirmPlanAssignment previous) {
    }

    /**
     * The current plan of a firm now (VP-RN-10, VP-RN-14), for the console and the firm's screen: the assignment, the
     * plan's current name, the usage and whether it is above the limits or the contracted tier.
     *
     * @param mismatch the tier of the usage now, above the contracted one; null without
     */
    public record PlanState(FirmPlanAssignment current, String currentPlanName, long companiesInUse, long usersInUse,
                            boolean companiesOver, boolean usersOver, Tier mismatch) {

        public boolean overLimit() {
            return companiesOver || usersOver;
        }
    }

    // ------------------------------------------------------------------ readings

    /** {@code GET /platform/firms/{id}/plan}. */
    @Transactional(readOnly = true)
    public FirmPlanDTO view(UUID firmId) {
        requireFirm(firmId);
        return view(firmId, accessService.accessOf(firmId));
    }

    private FirmPlanDTO view(UUID firmId, FirmAccess access) {
        PlanState state = state(firmId);
        Optional<String> notAssignable = validation.notAssignableReason(access);
        Tier mismatch = state.mismatch();
        return new FirmPlanDTO(state.current() == null ? null : mapper.toModel(state.current(), state.currentPlanName()),
                new FirmPlanDTO.Usage(state.companiesInUse(), state.usersInUse()),
                new FirmPlanDTO.OverLimit(state.companiesOver(), state.usersOver()),
                mismatch == null ? null : new FirmPlanDTO.TierMismatch(mismatch.fromCompanies(), mismatch.toCompanies(),
                        mismatch.monthlyAmount().setScale(PlanQuoteCalculator.MONEY_SCALE, PlanQuoteCalculator.ROUNDING)),
                notAssignable.isEmpty(), notAssignable.orElse(null), properties.isPlanLimitsEnforced());
    }

    /** The firm's plan now (no lock): the current assignment, the counts, above the limits and the tier mismatch. */
    @Transactional(readOnly = true)
    public PlanState state(UUID firmId) {
        FirmPlanAssignment current = assignmentRepository.findCurrent(firmId).orElse(null);
        long companies = companyRepository.countInUseByFirm(firmId);
        long users = userRepository.countByAccountingFirm_IdAndDeletedIsFalse(firmId);
        if (current == null) {
            return new PlanState(null, null, companies, users, false, false, null);
        }
        String planName = planRepository.findById(current.getPlanId()).map(PlatformPlan::getName).orElse(current.getPlanName());
        Tier mismatch = null;
        if (current.getTierFrom() != null) {
            mismatch = versionRepository.findById(current.getVersionId())
                    .flatMap(version -> PlanAssignmentCalculator.tierMismatch(version.terms(), current.getTierFrom(), companies))
                    .orElse(null);
        }
        return new PlanState(current, planName, companies, users,
                current.getMaxCompanies() != null && companies > current.getMaxCompanies(),
                current.getMaxUsers() != null && users > current.getMaxUsers(), mismatch);
    }

    /** {@code GET /platform/firms/{id}/plan/history}: newest first, 20 per page by default (100 at most). */
    @Transactional(readOnly = true)
    public Page<PlanAssignmentDTO> history(UUID firmId, int page, int size) {
        requireFirm(firmId);
        int pageSize = size < 1 ? HISTORY_PAGE_SIZE : Math.min(size, HISTORY_MAX_PAGE_SIZE);
        Page<FirmPlanAssignment> rows = assignmentRepository.history(firmId, PageRequest.of(Math.max(page, 0), pageSize));
        Map<UUID, String> names = planNames(rows.getContent().stream().map(FirmPlanAssignment::getPlanId).toList());
        return rows.map(row -> mapper.toModel(row, names.get(row.getPlanId())));
    }

    /** The current plan names of these plans, in one query (deleted plans included: the assignment outlives them). */
    public Map<UUID, String> planNames(Collection<UUID> planIds) {
        if (planIds.isEmpty()) {
            return Map.of();
        }
        return planRepository.findAllById(planIds.stream().distinct().toList()).stream()
                .collect(Collectors.toMap(PlatformPlan::getId, PlatformPlan::getName, (a, b) -> a));
    }

    /** The current assignments of these firms, in one query (the console's list, CT-VP-28). */
    @Transactional(readOnly = true)
    public Map<UUID, FirmPlanAssignment> currentOf(Collection<UUID> firmIds) {
        if (firmIds.isEmpty()) {
            return Map.of();
        }
        return assignmentRepository.findCurrentOf(firmIds).stream()
                .collect(Collectors.toMap(FirmPlanAssignment::getAccountingFirmId, Function.identity(), (a, b) -> a));
    }

    /**
     * {@code POST /platform/firms/{id}/plan/quote}: the assignment as {@code PUT} would write it, nothing written. The
     * same refusals, except above the limits (a warning) and a newer published version (quoted with the current one,
     * with the warning). The release's dialog quotes a TRIAL or BLOCKED firm too (VP-RN-02).
     */
    @Transactional(readOnly = true)
    public PlanAssignmentQuoteDTO quote(UUID firmId, PlanAssignmentRequestDTO body) {
        requireFirm(firmId);
        PlanAssignmentRequestDTO request = requireBody(body);
        validation.checkReleasable(accessService.accessOf(firmId));
        FirmPlanAssignment current = assignmentRepository.findCurrent(firmId).orElse(null);
        validation.checkNote(request.note());
        validation.checkReason(request.reason(), false);
        Offer offer = offerFor(firmId, request.planId());
        boolean versionChanged = request.planVersionId() != null && !offer.version().getId().equals(request.planVersionId());
        checkContactRequest(request.contactRequestId(), firmId);
        long companies = companyRepository.countInUseByFirm(firmId);
        long users = userRepository.countByAccountingFirm_IdAndDeletedIsFalse(firmId);
        FirmPlanAssignment draft = draft(firmId, offer, request, current, companies, users,
                accessService.now().truncatedTo(ChronoUnit.MICROS), validation.checkReason(request.reason(), false)).assignment();
        PlanAssignmentQuoteDTO.OverLimit overLimit = draft.isOverLimitAtAssignment()
                ? new PlanAssignmentQuoteDTO.OverLimit(companies, draft.getMaxCompanies(), users, draft.getMaxUsers()) : null;
        return new PlanAssignmentQuoteDTO(mapper.toQuote(draft, offer.plan().getName()),
                new PlanAssignmentQuoteDTO.Warnings(overLimit, versionChanged));
    }

    // ------------------------------------------------------------------ writes

    /** {@code PUT /platform/firms/{id}/plan}: a first assignment or a change, for an ACTIVE or PAST_DUE firm. */
    @Transactional
    public PlanAssignmentChangeDTO assign(UUID firmId, PlanAssignmentRequestDTO body) {
        requireFirm(firmId);
        PlanAssignmentRequestDTO request = requireBody(body);
        lockFirm(firmId);
        FirmSubscription subscription = subscriptionRepository.findForUpdate(firmId).orElse(null);
        validation.checkAssignable(accessService.evaluate(firmId, subscription));
        Written written = assignLocked(firmId, subscription, request, null, currentActor());
        return changeOf(written);
    }

    public PlanAssignmentChangeDTO changeOf(Written written) {
        Map<UUID, String> names = planNames(written.previous() == null ? List.of(written.current().getPlanId())
                : List.of(written.current().getPlanId(), written.previous().getPlanId()));
        return new PlanAssignmentChangeDTO(mapper.toModel(written.current(), names.get(written.current().getPlanId())),
                written.previous() == null ? null : mapper.toModel(written.previous(), names.get(written.previous().getPlanId())));
    }

    /**
     * The release with a plan (VP-RN-02): checked before the release is applied, so nothing is written when the firm's
     * situation does not allow it.
     */
    public void checkReleasable(FirmAccess access) {
        validation.checkReleasable(access);
    }

    /**
     * Assigns or changes the firm's plan inside the caller's transaction, which already holds the firm's lock and its
     * subscription read for update (the PUT and the release). A refusal propagates and the caller's transaction rolls
     * back: nothing of it is written.
     *
     * @param fallbackReason the reason of the action when the body has none (the release's)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Written assignLocked(UUID firmId, FirmSubscription subscription, PlanAssignmentRequestDTO request,
                                String fallbackReason, String actor) {
        FirmPlanAssignment current = assignmentRepository.findCurrentForUpdate(firmId).orElse(null);
        validation.checkExpected(request.expectedCurrentAssignmentId(), current);
        String reason = validation.checkReason(request.reason() == null || request.reason().isBlank() ? fallbackReason
                : request.reason(), current != null);
        validation.checkNote(request.note());
        Offer offer = offerFor(firmId, request.planId());
        validation.checkVersion(request.planVersionId(), offer.version());
        checkContactRequest(request.contactRequestId(), firmId);
        long companies = countLocking(companyRepository.countInUseLocking(firmId.toString()));
        long users = countLocking(userRepository.countInUseLocking(firmId.toString()));
        LocalDateTime now = accessService.now().truncatedTo(ChronoUnit.MICROS);
        Calculated calculated = draft(firmId, offer, request, current, companies, users, now, reason);
        validation.checkOverLimit(calculated.quote(), request.acknowledged());
        FirmPlanAssignment created = calculated.assignment();

        Map<String, Object> before = null;
        if (current != null) {
            before = current.snapshot();
            current.close(now, created.getStartsOn().minusDays(1), PlanAssignmentEndReason.REPLACED);
            // the closing reaches the database first: the unique current_firm_id is free for the new row
            assignmentRepository.saveAndFlush(current);
        }
        try {
            created = assignmentRepository.saveAndFlush(created);
        } catch (DataIntegrityViolationException e) {
            if (DuplicateKeys.isDuplicateKey(e)) {
                // another instance wrote a current assignment at the same time - uk_firm_plan_assignments_current held
                throw validation.stale(null);
            }
            throw e;
        }
        if (subscription != null) {
            subscription.setPlatformPlanId(created.getPlanId());
            subscriptionRepository.save(subscription);
        }
        if (request.contactRequestId() != null) {
            contactRequestRepository.closeOpenById(request.contactRequestId(), firmId, truncate(actor), now,
                    messageService.getMessage(REQUEST_NOTE));
        }
        eventService.recordFields(firmId, current == null ? FirmEventType.PLAN_ASSIGNED : FirmEventType.PLAN_CHANGED,
                before, created.snapshot(), reason, actor);
        log.info("platform.firm.plan.assigned firm={} assignment={} plan={} version={} kind={} direction={} overLimit={}",
                firmId, created.getId(), created.getPlanId(), created.getVersionId(), created.getKind(),
                created.getDirection(), created.isOverLimitAtAssignment());
        return new Written(created, current);
    }

    /** {@code POST /platform/firms/{id}/plan/end}: the firm goes back to "no plan" (still ACTIVE, no limit). */
    @Transactional
    public PlanAssignmentEndDTO.Response end(UUID firmId, PlanAssignmentEndDTO.Request body) {
        requireFirm(firmId);
        PlanAssignmentEndDTO.Request request = body == null ? new PlanAssignmentEndDTO.Request(null, null) : body;
        String reason = validation.checkReason(request.reason(), true);
        lockFirm(firmId);
        FirmSubscription subscription = subscriptionRepository.findForUpdate(firmId).orElse(null);
        FirmPlanAssignment current = assignmentRepository.findCurrentForUpdate(firmId).orElseThrow(validation::none);
        validation.checkExpected(request.expectedCurrentAssignmentId(), current);
        FirmPlanAssignment ended = endLocked(firmId, subscription, current, PlanAssignmentEndReason.ENDED, reason, currentActor());
        return new PlanAssignmentEndDTO.Response(mapper.toModel(ended, planNames(List.of(ended.getPlanId())).get(ended.getPlanId())));
    }

    /**
     * VP-RN-08: convert-to-trial and cancel end the current assignment, in the action's transaction (the firm's lock is
     * held). Without one, nothing.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void endOnAccessAction(UUID firmId, FirmSubscription subscription, PlanAssignmentEndReason why, String reason,
                                  String actor) {
        assignmentRepository.findCurrentForUpdate(firmId)
                .ifPresent(current -> endLocked(firmId, subscription, current, why, reason, actor));
    }

    private FirmPlanAssignment endLocked(UUID firmId, FirmSubscription subscription, FirmPlanAssignment current,
                                         PlanAssignmentEndReason why, String reason, String actor) {
        Map<String, Object> before = current.snapshot();
        current.close(accessService.now().truncatedTo(ChronoUnit.MICROS), accessService.today(), why);
        assignmentRepository.saveAndFlush(current);
        if (subscription != null) {
            subscription.setPlatformPlanId(null);
            subscriptionRepository.save(subscription);
        }
        eventService.recordFields(firmId, FirmEventType.PLAN_ENDED, before, current.snapshot(), reason, actor);
        log.info("platform.firm.plan.ended firm={} assignment={} reason={}", firmId, current.getId(), why);
        return current;
    }

    // ------------------------------------------------------------------ helpers

    /** An assignment calculated (not written yet) and its quote. */
    private record Calculated(FirmPlanAssignment assignment, PlanAssignmentQuote quote) {
    }

    /**
     * The assignment calculated for this request, not written: quote, start, kind and direction, and the memory.
     * Refusals of the calculator become the error body.
     */
    private Calculated draft(UUID firmId, Offer offer, PlanAssignmentRequestDTO request, FirmPlanAssignment current,
                             long companies, long users, LocalDateTime now, String reason) {
        PlanVersionTerms terms = offer.version().terms();
        PlanAssignmentCalculator.Current previous = current == null ? null : current.asCurrent();
        try {
            PlanAssignmentQuote quote = PlanAssignmentCalculator.quote(offer.version().getNumber(), terms, request.cycle(),
                    request.tierFromCompanies(), companies, users);
            LocalDate start = PlanAssignmentCalculator.checkStart(request.startsOn(), now.toLocalDate(), previous);
            PlanAssignmentCalculator.Change change = PlanAssignmentCalculator.change(previous, offer.plan().getId(),
                    offer.version().getId(), quote);
            List<String> memory = texts.memory(offer.plan().getName(), terms.priceStatus(), terms.pricingModel(), quote, now);
            FirmPlanAssignment assignment = FirmPlanAssignment.of(new FirmPlanAssignment.Draft(firmId, offer.plan(),
                    offer.version(), quote, start, now, change.kind(), change.direction(), users, memory,
                    request.contactRequestId(), validation.checkNote(request.note()), reason));
            return new Calculated(assignment, quote);
        } catch (PlanAssignmentRefusal refusal) {
            throw validation.refused(refusal);
        }
    }

    /**
     * VP-RN-03: active, not deleted, PUBLIC or PRIVATE offered to the firm, with a PUBLISHED version - otherwise 400
     * {@code plan.unavailable} (the same answer for another firm's private plan: nothing about it is revealed).
     */
    private Offer offerFor(UUID firmId, UUID planId) {
        if (planId == null) {
            throw validation.planUnavailable();
        }
        PlatformPlan plan = planRepository.findFirstByIdAndDeletedIsFalse(planId)
                .filter(PlatformPlan::isActive)
                .filter(found -> found.isPublic() || planFirmRepository.plansOf(firmId).contains(found.getId()))
                .orElseThrow(validation::planUnavailable);
        PlatformPlanVersion published = versionRepository.findFirstByPlanIdAndStatus(planId, PlanVersionStatus.PUBLISHED)
                .orElseThrow(validation::planUnavailable);
        return new Offer(plan, published);
    }

    private void checkContactRequest(UUID requestId, UUID firmId) {
        if (requestId != null) {
            validation.checkContactRequest(requestId, contactRequestRepository.findFirmIdOf(requestId), firmId);
        }
    }

    /** VP-RN-19: the firm's lock, waiting at most 5 s (then 409 error.plan.limit.busy); the session's wait is restored. */
    private void lockFirm(UUID firmId) {
        Integer previousWait = firmRepository.findLockWaitTimeout();
        firmRepository.setLockWaitTimeout(LOCK_WAIT_SECONDS);
        try {
            firmRepository.lock(firmId);
        } catch (PessimisticLockingFailureException | QueryTimeoutException e) {
            log.warn("platform.firm.plan.busy firm={}", firmId);
            throw new ConflictException("error.plan.limit.busy", messageService.getMessage("error.plan.limit.busy"));
        } finally {
            firmRepository.setLockWaitTimeout(previousWait == null || previousWait < 1 ? 50 : previousWait);
        }
    }

    private void requireFirm(UUID firmId) {
        if (firmRepository.findFirstByIdAndDeletedIsFalse(firmId).isEmpty()) {
            throw new ResourceNotFoundException(FIRM_NOT_FOUND, messageService.getMessage(FIRM_NOT_FOUND));
        }
    }

    private PlanAssignmentRequestDTO requireBody(PlanAssignmentRequestDTO body) {
        if (body == null) {
            throw validation.planUnavailable();
        }
        return body;
    }

    private String currentActor() {
        return currentUserService.getCurrentUser().map(User::getLogin).orElse(FirmEventService.SYSTEM);
    }

    private static String truncate(String actor) {
        return actor.length() > ACTOR_MAX ? actor.substring(0, ACTOR_MAX) : actor;
    }

    private static long countLocking(Long count) {
        return count == null ? 0 : count;
    }

    /** {@code subscriptionsCount} of the catalog: current assignments per plan, in one query. */
    @Transactional(readOnly = true)
    public Map<UUID, Long> currentCountByPlan(Collection<UUID> planIds) {
        return new HashMap<>(assignmentRepository.countCurrentByPlan(planIds));
    }

    /** VP-RN-15: the monthly equivalent of an annual cycle (text only, "equivale a"); null on the monthly cycle. */
    public static BigDecimal monthlyEquivalent(FirmPlanAssignment assignment) {
        return assignment.getAnnualGross() == null ? null : PlanAssignmentCalculator.monthlyEquivalent(assignment.getCycleAmount());
    }
}
