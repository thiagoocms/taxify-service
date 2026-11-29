package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Feature rollout through the platform console (spec 2026-11-29-rollout-funcionalidades-mvp, section 8),
 * {@code taxify.feature-flags.*} in application.yaml. Born off: with {@code enabled=false} only the ceilings (the
 * environment variables) count - the behaviour of before the module - and the console is read-only. Switched on at the
 * EC2 by Tony (go-live).
 */
@Component
@ConfigurationProperties(prefix = "taxify.feature-flags")
public class FeatureFlagsProperties {

    public static final int MIN_REFRESH_SECONDS = 5;

    /** TAXIFY_FEATURE_FLAGS_ENABLED. */
    private boolean enabled = false;
    /** TAXIFY_FEATURE_FLAGS_REFRESH_SECONDS - how often each instance reads the revision (ROM-RN-08); at least 5. */
    private int refreshSeconds = 15;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getRefreshSeconds() {
        return refreshSeconds;
    }

    public void setRefreshSeconds(int refreshSeconds) {
        this.refreshSeconds = refreshSeconds;
    }

    /** The interval in use: below 5 counts as 5. */
    public int effectiveRefreshSeconds() {
        return Math.max(MIN_REFRESH_SECONDS, refreshSeconds);
    }
}
