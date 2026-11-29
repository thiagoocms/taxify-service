package br.com.cshub.taxify.service.platformplan;

import br.com.cshub.taxify.common.ChangeStamps;
import br.com.cshub.taxify.common.ChangeStamps.Stamp;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.dto.platformplan.PlanVersionDTO;
import br.com.cshub.taxify.dto.platformplan.PlanVersionUpdateDTO;
import br.com.cshub.taxify.enumerated.PlanVersionStatus;
import br.com.cshub.taxify.enumerated.PlatformPlanEventType;
import br.com.cshub.taxify.mapper.PlatformPlanMapper;
import br.com.cshub.taxify.repository.PlatformPlanRepository;
import br.com.cshub.taxify.repository.PlatformPlanVersionRepository;
import br.com.cshub.taxify.validation.PlatformPlanValidation;
import br.com.cshub.taxify.validation.PlatformPlanVersionValidation;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The versions of a Taxify plan (CC-RN-01, CC-RN-01b): a new DRAFT copied from the published one, the edition of a
 * DRAFT, and the publication with a reason that turns the previous published version into SUPERSEDED.
 * <ul>
 *   <li>Every write locks the plan's row first and reads under READ COMMITTED: two admins (on one instance or two)
 *       are served one after the other, and the second sees what the first committed - publishing a version that is no
 *       longer DRAFT is 409 {@code version.immutable} (CT-03d), creating a second draft is 409 {@code draft.exists}
 *       (CT-03e).</li>
 *   <li>The unique keys of {@code published_plan_id} and {@code draft_plan_id} hold even without the lock.</li>
 *   <li>A published or superseded version never changes: the entity refuses it, and this service checks it before.</li>
 * </ul>
 */
@Service
public class PlatformPlanVersionService {

    private final PlatformPlanRepository planRepository;
    private final PlatformPlanVersionRepository versionRepository;
    private final PlatformPlanValidation planValidation;
    private final PlatformPlanVersionValidation validation;
    private final PlatformPlanMapper mapper;
    private final PlanEventRecorder events;
    private final ChangeStamps changeStamps;

    public PlatformPlanVersionService(PlatformPlanRepository planRepository, PlatformPlanVersionRepository versionRepository,
                                      PlatformPlanValidation planValidation, PlatformPlanVersionValidation validation,
                                      PlatformPlanMapper mapper, PlanEventRecorder events, ChangeStamps changeStamps) {
        this.planRepository = planRepository;
        this.versionRepository = versionRepository;
        this.planValidation = planValidation;
        this.validation = validation;
        this.mapper = mapper;
        this.events = events;
        this.changeStamps = changeStamps;
    }

    /** {@code POST /platform/plans/{id}/versions}: the next number, a DRAFT copy of the published version (or empty). */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlanVersionDTO create(UUID planId) {
        Stamp stamp = changeStamps.now();
        lockOrNotFound(planId);
        if (versionRepository.findFirstByPlanIdAndStatus(planId, PlanVersionStatus.DRAFT).isPresent()) {
            throw validation.draftExists();
        }
        int next = versionRepository.maxNumber(planId) + 1;
        Optional<PlatformPlanVersion> published = versionRepository.findFirstByPlanIdAndStatus(planId, PlanVersionStatus.PUBLISHED);
        PlatformPlanVersion draft = published.map(source -> source.copyAsDraft(next))
                .orElseGet(() -> PlatformPlanVersion.draft(planId, next, PlanVersionTerms.EMPTY));
        flushOr(() -> versionRepository.save(draft), validation::draftExists);
        events.version(draft, PlatformPlanEventType.VERSION_CREATED, published.map(PlatformPlanVersion::snapshot).orElse(null),
                draft.snapshot(), null, stamp, 0);
        return mapper.toVersion(draft);
    }

    /** {@code PUT /platform/plans/{id}/versions/{versionId}}: only a DRAFT; no event when nothing changed. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlanVersionDTO update(UUID planId, UUID versionId, PlanVersionUpdateDTO body) {
        Stamp stamp = changeStamps.now();
        lockOrNotFound(planId);
        PlatformPlanVersion version = validation.checkVersion(planId, versionId);
        validation.checkDraft(version);
        PlanVersionTerms terms = validation.checkTerms(body);
        Map<String, Object> before = version.snapshot();
        version.edit(terms);
        versionRepository.saveAndFlush(version);
        Map<String, Object> after = version.snapshot();
        if (!Objects.equals(before, after)) {
            events.version(version, PlatformPlanEventType.VERSION_UPDATED, before, after, null, stamp, 0);
        }
        return mapper.toVersion(version);
    }

    /**
     * {@code POST /platform/plans/{id}/versions/{versionId}/publish}: the DRAFT becomes the one PUBLISHED and the previous
     * one SUPERSEDED, with the reason in the trail. The previous one is written first, so the unique key of the
     * published version never sees two.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlanVersionDTO publish(UUID planId, UUID versionId, String reasonText) {
        String reason = validation.checkReason(reasonText);
        Stamp stamp = changeStamps.now();
        lockOrNotFound(planId);
        PlatformPlanVersion version = validation.checkVersion(planId, versionId);
        validation.checkDraft(version);
        validation.checkPublishable(version);
        int order = 0;
        Optional<PlatformPlanVersion> previous = versionRepository.findFirstByPlanIdAndStatus(planId, PlanVersionStatus.PUBLISHED);
        if (previous.isPresent()) {
            PlatformPlanVersion superseded = previous.get();
            Map<String, Object> before = superseded.snapshot();
            superseded.supersede(stamp.at());
            flushOr(() -> versionRepository.save(superseded), validation::immutable);
            events.version(superseded, PlatformPlanEventType.VERSION_SUPERSEDED, before, superseded.snapshot(), reason, stamp,
                    order++);
        }
        Map<String, Object> before = version.snapshot();
        version.publish(stamp.login(), stamp.at());
        flushOr(() -> versionRepository.save(version), validation::immutable);
        events.version(version, PlatformPlanEventType.VERSION_PUBLISHED, before, version.snapshot(), reason, stamp, order);
        return mapper.toVersion(version);
    }

    private void lockOrNotFound(UUID planId) {
        if (!planRepository.lock(planId)) {
            throw planValidation.notFound();
        }
    }

    /** Writes now; a duplicate on one of the unique keys is the other admin's write, committed first (409). */
    private void flushOr(Runnable write, Supplier<RuntimeException> onDuplicate) {
        try {
            write.run();
            versionRepository.flush();
        } catch (DataIntegrityViolationException e) {
            if (!DuplicateKeys.isDuplicateKey(e)) {
                throw e;
            }
            throw onDuplicate.get();
        }
    }
}
