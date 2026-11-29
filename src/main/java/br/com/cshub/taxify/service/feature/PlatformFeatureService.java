package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.common.ChangeStamps;
import br.com.cshub.taxify.common.ChangeStamps.Stamp;
import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.domain.feature.FeatureChangePolicy;
import br.com.cshub.taxify.domain.feature.FeatureDefinition;
import br.com.cshub.taxify.domain.feature.FeatureFlag;
import br.com.cshub.taxify.domain.feature.FeatureFlagEvent;
import br.com.cshub.taxify.dto.feature.FeatureChangeDTOs.FirmsChange;
import br.com.cshub.taxify.dto.feature.FeatureChangeDTOs.KillSwitchChange;
import br.com.cshub.taxify.dto.feature.FeatureChangeDTOs.StageChange;
import br.com.cshub.taxify.dto.feature.FeatureEventDTO;
import br.com.cshub.taxify.dto.feature.PlatformFeatureDTO;
import br.com.cshub.taxify.dto.feature.PlatformFeatureDetailDTO;
import br.com.cshub.taxify.dto.feature.PlatformFeaturePageDTO;
import br.com.cshub.taxify.enumerated.FeatureEventType;
import br.com.cshub.taxify.enumerated.FeatureOwnerAction;
import br.com.cshub.taxify.enumerated.FeatureStage;
import br.com.cshub.taxify.mapper.PlatformFeatureMapper;
import br.com.cshub.taxify.repository.FeatureFlagEventRepository;
import br.com.cshub.taxify.repository.FeatureFlagFirmRepository;
import br.com.cshub.taxify.repository.FeatureFlagFirmRepository.FirmRow;
import br.com.cshub.taxify.repository.FeatureFlagRepository;
import br.com.cshub.taxify.repository.FeatureFlagRevisionRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccess;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.validation.FeatureFlagValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The feature console of the platform (spec 2026-11-29-rollout-funcionalidades-mvp, ROM-RN-04, ROM-RN-08, ROM-RN-11,
 * ROM-RN-13): the list, the detail, the history and the three changes (stage, kill switch, firm list). Reads come from
 * the database (never from the instance's photo), with a fixed number of queries.
 *
 * <p>Every change, in one transaction: the feature's row locked ({@code SELECT ... FOR UPDATE}), the {@code version}
 * the console read compared (another one = 409 with {@code currentVersion}), the owner's rule (403 with {@code action}),
 * the change, its event and {@code revision = revision + 1}. A change that changes nothing answers 200 with no event and
 * no new revision. After the commit this instance reloads its photo at once; the other one within the refresh interval.
 * With the module off, every change is 409 {@code error.feature.module.disabled}.
 */
@Service
public class PlatformFeatureService {

    private static final Logger log = LoggerFactory.getLogger(PlatformFeatureService.class);
    static final int PAGE_SIZE = 50;
    static final int MAX_PAGE_SIZE = 100;

    private final FeatureFlagRepository flagRepository;
    private final FeatureFlagFirmRepository firmRepository;
    private final FeatureFlagEventRepository eventRepository;
    private final FeatureFlagRevisionRepository revisionRepository;
    private final FeatureCatalog catalog;
    private final FeatureService featureService;
    private final FeatureFlagValidation validation;
    private final PlatformFeatureMapper mapper;
    private final FirmAccessService firmAccessService;
    private final PlatformAdminService platformAdminService;
    private final CurrentUserService currentUserService;
    private final ChangeStamps changeStamps;

    public PlatformFeatureService(FeatureFlagRepository flagRepository, FeatureFlagFirmRepository firmRepository,
                                  FeatureFlagEventRepository eventRepository, FeatureFlagRevisionRepository revisionRepository,
                                  FeatureCatalog catalog, FeatureService featureService, FeatureFlagValidation validation,
                                  PlatformFeatureMapper mapper, FirmAccessService firmAccessService,
                                  PlatformAdminService platformAdminService, CurrentUserService currentUserService,
                                  ChangeStamps changeStamps) {
        this.flagRepository = flagRepository;
        this.firmRepository = firmRepository;
        this.eventRepository = eventRepository;
        this.revisionRepository = revisionRepository;
        this.catalog = catalog;
        this.featureService = featureService;
        this.validation = validation;
        this.mapper = mapper;
        this.firmAccessService = firmAccessService;
        this.platformAdminService = platformAdminService;
        this.currentUserService = currentUserService;
        this.changeStamps = changeStamps;
    }

    // ------------------------------------------------------------------ readings

    /**
     * {@code GET /platform/features}: two queries (the catalog and the counts of firms) and the viewer (the request's
     * user). Fixed order: application, stage in the order of ROM-RN-02, key. {@code q} looks in the key and the name.
     */
    @Transactional(readOnly = true)
    public PlatformFeaturePageDTO list(String application, String stage, String q, int page, int size) {
        FeatureStage stageFilter = stage == null || stage.isBlank() ? null : validation.checkStage(stage);
        String search = q == null || q.isBlank() ? null : q.strip().toLowerCase(Locale.ROOT);
        String app = application == null || application.isBlank() ? null : application.strip();
        Map<UUID, Integer> counts = firmRepository.countByFlag();
        boolean moduleEnabled = featureService.moduleEnabled();
        List<PlatformFeatureDTO> all = flagRepository.findCatalog().stream()
                .filter(flag -> app == null || app.equals(flag.getApplication()))
                .filter(flag -> stageFilter == null || stageFilter == flag.getStage())
                .filter(flag -> search == null || flag.getKey().toLowerCase(Locale.ROOT).contains(search)
                        || flag.getName().toLowerCase(Locale.ROOT).contains(search))
                .sorted(Comparator.comparing(FeatureFlag::getApplication)
                        .thenComparing(flag -> flag.getStage() == null ? Integer.MAX_VALUE : flag.getStage().ordinal())
                        .thenComparing(FeatureFlag::getKey))
                .map(flag -> toItem(flag, counts.getOrDefault(flag.getId(), 0), moduleEnabled))
                .toList();
        int pageSize = size < 1 ? PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        int number = Math.max(page, 0);
        int from = (int) Math.min((long) number * pageSize, all.size());
        List<PlatformFeatureDTO> content = all.subList(from, Math.min(all.size(), from + pageSize));
        int totalPages = (all.size() + pageSize - 1) / pageSize;
        return new PlatformFeaturePageDTO(content, all.size(), totalPages, number, pageSize, content.size(), number == 0,
                number + 1 >= totalPages, content.isEmpty(), new PlatformFeaturePageDTO.Viewer(viewerIsOwner()), moduleEnabled);
    }

    /** {@code GET /platform/features/{key}}: the feature, its firms by name with their situation (three queries). */
    @Transactional(readOnly = true)
    public PlatformFeatureDetailDTO detail(String key) {
        return detailOf(flagRepository.findByKey(key).orElseThrow(validation::notFound));
    }

    /** {@code GET /platform/features/{key}/events}: newest first, 50 per page by default (100 at most). */
    @Transactional(readOnly = true)
    public Page<FeatureEventDTO> events(String key, int page, int size) {
        FeatureFlag flag = flagRepository.findByKey(key).orElseThrow(validation::notFound);
        int pageSize = size < 1 ? PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        return eventRepository.history(flag.getId(), PageRequest.of(Math.max(page, 0), pageSize)).map(mapper::toEvent);
    }

    // ------------------------------------------------------------------ changes

    /** {@code PUT /stage}: entering or leaving GENERAL is the owner's only (any feature). */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformFeatureDetailDTO changeStage(String key, StageChange body) {
        FeatureStage to = validation.checkStage(body == null ? null : body.stage());
        String reason = validation.checkReason(body.reason());
        Change change = begin(key, body.version());
        FeatureFlag flag = change.flag();
        FeatureStage from = flag.getStage();
        if (from == to) {
            return detailOf(flag);
        }
        change.requireOwner(FeatureChangePolicy.ownerActionForStage(from, to));
        flag.changeStage(to, change.stamp());
        return change.commit(FeatureEventType.STAGE_CHANGED, Map.of("stage", from == null ? "" : from.name()),
                Map.of("stage", to.name()), reason);
    }

    /** {@code PUT /kill-switch}: any platform admin turns it on; releasing a feature that requires the owner is the owner's. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformFeatureDetailDTO changeKillSwitch(String key, KillSwitchChange body) {
        boolean wanted = validation.checkActive(body == null ? null : body.active());
        String reason = validation.checkReason(body.reason());
        Change change = begin(key, body.version());
        FeatureFlag flag = change.flag();
        if (flag.isKillSwitch() == wanted) {
            return detailOf(flag);
        }
        change.requireOwner(FeatureChangePolicy.ownerActionForKillSwitch(requiresOwner(flag), flag.isKillSwitch(), wanted));
        flag.setKillSwitch(wanted, change.stamp());
        return change.commit(wanted ? FeatureEventType.KILL_SWITCH_ON : FeatureEventType.KILL_SWITCH_OFF,
                Map.of("killSwitch", !wanted), Map.of("killSwitch", wanted), reason);
    }

    /** {@code PUT /firms}: the whole list, any platform admin, any stage; the event keeps the ids in and out. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformFeatureDetailDTO replaceFirms(String key, FirmsChange body) {
        Set<UUID> wanted = validation.checkFirms(body == null ? null : body.firmIds());
        String reason = validation.checkReason(body.reason());
        Change change = begin(key, body.version());
        FeatureFlag flag = change.flag();
        Set<UUID> current = firmRepository.firmIdsOf(flag.getId());
        List<UUID> added = wanted.stream().filter(id -> !current.contains(id)).sorted().toList();
        List<UUID> removed = current.stream().filter(id -> !wanted.contains(id)).sorted().toList();
        if (added.isEmpty() && removed.isEmpty()) {
            return detailOf(flag);
        }
        firmRepository.change(flag.getId(), added, removed, change.stamp().login(), change.stamp().at());
        flag.firmsChanged(change.stamp());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("added", added.stream().map(UUID::toString).toList());
        after.put("removed", removed.stream().map(UUID::toString).toList());
        after.put("firmCount", wanted.size());
        return change.commit(FeatureEventType.FIRMS_CHANGED, Map.of("firmCount", current.size()), after, reason);
    }

    /** The module is on, the feature exists and is locked, and the console read its current version. */
    private Change begin(String key, Long version) {
        if (!featureService.moduleEnabled()) {
            throw validation.moduleDisabled();
        }
        if (key == null || !flagRepository.lock(key)) {
            throw validation.notFound();
        }
        FeatureFlag flag = flagRepository.findByKey(key).orElseThrow(validation::notFound);
        if (version == null || version != flag.getVersion()) {
            throw validation.concurrentUpdate(flag.getVersion());
        }
        Stamp stamp = changeStamps.now();
        boolean owner = currentUserService.getCurrentUser().map(platformAdminService::isPlatformOwner).orElse(false);
        return new Change(flag, stamp, owner);
    }

    /** One change in progress: who, when, and the feature locked. */
    private final class Change {

        private final FeatureFlag flag;
        private final Stamp stamp;
        private final boolean owner;

        private Change(FeatureFlag flag, Stamp stamp, boolean owner) {
            this.flag = flag;
            this.stamp = stamp;
            this.owner = owner;
        }

        FeatureFlag flag() {
            return flag;
        }

        Stamp stamp() {
            return stamp;
        }

        /** ROM-RN-04: 403 {@code error.feature.flag.owner.required} with the action; nothing changes. */
        void requireOwner(Optional<FeatureOwnerAction> action) {
            if (action.isPresent() && !owner) {
                log.info("feature.owner.denied key={} action={} actorUserId={}", flag.getKey(), action.get(), stamp.userId());
                throw validation.ownerRequired(action.get());
            }
        }

        /** The event and the new revision in this transaction; this instance reloads its photo after the commit. */
        PlatformFeatureDetailDTO commit(FeatureEventType type, Map<String, Object> before, Map<String, Object> after,
                                        String reason) {
            flagRepository.saveAndFlush(flag);
            eventRepository.save(new FeatureFlagEvent(flag.getId(), type, mapper.json(before), mapper.json(after), reason,
                    stamp.userId(), stamp.login(), owner, stamp.at()));
            long revision = revisionRepository.increment(stamp.at());
            log.info("feature.flag.changed key={} type={} actorUserId={} owner={} revision={}", flag.getKey(), type,
                    stamp.userId(), owner, revision);
            reloadAfterCommit();
            return detailOf(flag);
        }
    }

    private void reloadAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            featureService.refresh();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                featureService.refresh();
            }
        });
    }

    // ------------------------------------------------------------------ views

    private PlatformFeatureDetailDTO detailOf(FeatureFlag flag) {
        List<FirmRow> rows = firmRepository.firmsOf(flag.getId());
        Map<UUID, FirmAccess> access = firmAccessService.accessOf(rows.stream().map(FirmRow::firmId).toList());
        List<PlatformFeatureDetailDTO.Firm> firms = rows.stream()
                .map(row -> new PlatformFeatureDetailDTO.Firm(row.firmId().toString(), row.name(),
                        access.get(row.firmId()) == null ? null : access.get(row.firmId()).status(),
                        PlatformFeatureMapper.recife(row.addedAt()), row.addedBy()))
                .toList();
        boolean moduleEnabled = featureService.moduleEnabled();
        return PlatformFeatureDetailDTO.of(toItem(flag, firms.size(), moduleEnabled), firms,
                new PlatformFeaturePageDTO.Viewer(viewerIsOwner()), moduleEnabled);
    }

    private PlatformFeatureDTO toItem(FeatureFlag flag, int firmCount, boolean moduleEnabled) {
        return mapper.toItem(flag, catalog.find(flag.getKey()).orElse(null), firmCount, moduleEnabled);
    }

    private boolean requiresOwner(FeatureFlag flag) {
        return flag.isRequiresOwner() || catalog.find(flag.getKey()).map(FeatureDefinition::requiresOwner).orElse(false);
    }

    private boolean viewerIsOwner() {
        return currentUserService.getCurrentUser().map(platformAdminService::isPlatformOwner).orElse(false);
    }
}
