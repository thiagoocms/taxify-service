package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.feature.FeatureContext;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.service.feature.FeatureService;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The switches of the state portal capture (spec 2026-12-04, PES-RN-03 and PES-RN-16):
 * <ul>
 *   <li>import: the ceiling {@code TAXIFY_STATE_PORTAL_IMPORT_ENABLED} and, under it, the feature
 *       {@code taxify.capture.state-portal-import} of the catalog per firm (with the catalog off, the firms of
 *       {@code TAXIFY_STATE_PORTAL_FIRMS}); off = 404 {@code error.stateportal.disabled} and no channel;</li>
 *   <li>collector: also the ceiling {@code TAXIFY_STATE_PORTAL_COLLECTOR_ENABLED} and the feature
 *       {@code taxify.capture.state-portal-collector}; off = 404 {@code error.stateportal.collector.disabled}.</li>
 * </ul>
 */
@Component
public class StatePortalAccess {

    public static final String DISABLED = "error.stateportal.disabled";
    public static final String COLLECTOR_DISABLED = "error.stateportal.collector.disabled";

    private final StatePortalProperties properties;
    private final FeatureService featureService;
    private final MessageService messageService;

    public StatePortalAccess(StatePortalProperties properties, FeatureService featureService, MessageService messageService) {
        this.properties = properties;
        this.featureService = featureService;
        this.messageService = messageService;
    }

    public boolean importCeilingOn() {
        return properties.isImportEnabled();
    }

    public boolean importEnabledFor(UUID firmId) {
        return properties.isImportEnabled() && released(FeatureKeys.STATE_PORTAL_IMPORT, firmId);
    }

    public boolean collectorEnabledFor(UUID firmId) {
        return importEnabledFor(firmId) && properties.getCollector().isEnabled()
                && released(FeatureKeys.STATE_PORTAL_COLLECTOR, firmId);
    }

    public void requireImport(UUID firmId) {
        if (!importEnabledFor(firmId)) {
            throw new ResourceNotFoundException(DISABLED, messageService.getMessage(DISABLED));
        }
    }

    public void requireCollector(UUID firmId) {
        requireImport(firmId);
        if (!collectorEnabledFor(firmId)) {
            throw new ResourceNotFoundException(COLLECTOR_DISABLED, messageService.getMessage(COLLECTOR_DISABLED));
        }
    }

    private boolean released(String key, UUID firmId) {
        if (firmId == null) {
            return false;
        }
        if (featureService.moduleEnabled()) {
            return featureService.isEnabled(key, FeatureContext.system(firmId));
        }
        return properties.firmIds().contains(firmId);
    }
}
