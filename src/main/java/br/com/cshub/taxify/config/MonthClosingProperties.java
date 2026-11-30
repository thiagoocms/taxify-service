package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Month closing, phase 1 (spec 2026-11-30-fechamento-mes-etapas-4-a-6, FM-RN-18), {@code taxify.month-closing.*} in
 * application.yaml. Born off: with {@code enabled=false} the routes answer 404 {@code error.feature.not.available} and no
 * obligation pendency is generated - switched on at the EC2 by Tony after the Fiscal confirmed the catalog (P-FM-01).
 */
@Component
@ConfigurationProperties(prefix = "taxify.month-closing")
public class MonthClosingProperties {

    /** TAXIFY_MONTH_CLOSING_ENABLED: the ceiling of the feature. */
    private boolean enabled = false;
    /** TAXIFY_MONTH_CLOSING_DUE_SOON_BUSINESS_DAYS: business days before the deadline that count as "due soon". */
    private int dueSoonBusinessDays = 3;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getDueSoonBusinessDays() {
        return dueSoonBusinessDays;
    }

    public void setDueSoonBusinessDays(int dueSoonBusinessDays) {
        this.dueSoonBusinessDays = dueSoonBusinessDays;
    }

    /** The window in use: never negative. */
    public int effectiveDueSoonBusinessDays() {
        return Math.max(0, dueSoonBusinessDays);
    }
}
