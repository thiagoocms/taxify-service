package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.FeatureFlagsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps the instance's photo of the catalog fresh (ROM-RN-08): at startup, and then every
 * {@code TAXIFY_FEATURE_FLAGS_REFRESH_SECONDS} (at least 5) it reads only the revision - one query per instance and per
 * interval - and reloads when it moved. With two instances a change counts on both within twice the interval (30 s by
 * default). Read-only: safe with two instances, no lock needed; an {@link AtomicBoolean} against overlap. Nothing runs
 * with the module off.
 */
@Component
public class FeatureFlagRefreshScheduler {

    private static final Logger log = LoggerFactory.getLogger(FeatureFlagRefreshScheduler.class);

    private final FeatureService featureService;
    private final FeatureFlagsProperties properties;
    private final PlatformAdminService platformAdminService;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public FeatureFlagRefreshScheduler(FeatureService featureService, FeatureFlagsProperties properties,
                                       PlatformAdminService platformAdminService) {
        this.featureService = featureService;
        this.properties = properties;
        this.platformAdminService = platformAdminService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        log.info("feature.flags.mode enabled={} owners={} refreshSeconds={}", properties.isEnabled(),
                platformAdminService.ownerLoginCount(), properties.effectiveRefreshSeconds());
        tick();
    }

    @Scheduled(fixedDelayString = "#{T(java.lang.Math).max(5, ${taxify.feature-flags.refresh-seconds:15})}",
            initialDelayString = "#{T(java.lang.Math).max(5, ${taxify.feature-flags.refresh-seconds:15})}",
            timeUnit = TimeUnit.SECONDS)
    public void tick() {
        if (!properties.isEnabled() || !running.compareAndSet(false, true)) {
            return;
        }
        try {
            featureService.refresh();
        } finally {
            running.set(false);
        }
    }
}
