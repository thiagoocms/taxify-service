package br.com.cshub.taxify.service.platformplan;

import br.com.cshub.taxify.common.ChangeStamps.Stamp;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanEvent;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.enumerated.PlatformPlanEventType;
import br.com.cshub.taxify.mapper.PlatformPlanMapper;
import br.com.cshub.taxify.repository.PlatformPlanEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * The trail of the catalog (CC-RN-01e): one {@code platform_plan_events} row per action, in the caller's transaction
 * (the action and its event commit together), and the log {@code platform.plan.changed} with ids and the type only -
 * never a value. Several events of one action keep their order: each takes the stamp plus its position in microseconds.
 */
@Component
public class PlanEventRecorder {

    private static final Logger log = LoggerFactory.getLogger(PlanEventRecorder.class);
    static final int REASON_MAX = 500;

    private final PlatformPlanEventRepository repository;
    private final PlatformPlanMapper mapper;

    public PlanEventRecorder(PlatformPlanEventRepository repository, PlatformPlanMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    /** An event of the plan itself (no version). */
    public void plan(UUID planId, PlatformPlanEventType type, Map<String, Object> before, Map<String, Object> after,
                     Stamp stamp, int order) {
        write(planId, null, null, type, before, after, null, stamp, order);
    }

    /** An event of a version. */
    public void version(PlatformPlanVersion version, PlatformPlanEventType type, Map<String, Object> before,
                        Map<String, Object> after, String reason, Stamp stamp, int order) {
        write(version.getPlanId(), version.getId(), version.getNumber(), type, before, after, reason, stamp, order);
    }

    private void write(UUID planId, UUID versionId, Integer versionNumber, PlatformPlanEventType type,
                       Map<String, Object> before, Map<String, Object> after, String reason, Stamp stamp, int order) {
        LocalDateTime at = stamp.at().plusNanos(order * 1000L);
        repository.save(new PlatformPlanEvent(planId, versionId, versionNumber, type, mapper.json(before), mapper.json(after),
                truncate(reason), stamp.login(), at));
        log.info("platform.plan.changed plan={} version={} type={}", planId, versionNumber, type);
    }

    private static String truncate(String reason) {
        return reason == null || reason.length() <= REASON_MAX ? reason : reason.substring(0, REASON_MAX);
    }
}
