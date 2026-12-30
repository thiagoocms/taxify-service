package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Manual rectification of a note (spec 2026-12-30-retificacao-unitaria-nota, section 8), {@code taxify.manual-rectification.*}
 * in application.yaml. Born off: with {@code enabled=false} the write routes answer 404
 * {@code error.fiscalXml.manualRectification.disabled}, but the assembly of the rectified version keeps honouring the manual
 * corrections already stored (MR-RN-16) - switched on at the EC2 by Tony.
 */
@Component
@ConfigurationProperties(prefix = "taxify.manual-rectification")
public class ManualRectificationProperties {

    /** TAXIFY_MANUAL_RECTIFICATION_ENABLED: the ceiling of the feature. */
    private boolean enabled = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
