package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.feature.FeatureContext;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.service.feature.FeatureService;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The switch of the month closing (FM-RN-17, FM-RN-18): the ceiling {@code TAXIFY_MONTH_CLOSING_ENABLED} and, with the
 * feature module on, the stage for the user firm. Off answers 404 {@code error.feature.not.available} on every route of the
 * phase (the platform console that registers the catalog and the holidays is not behind it - it has to be filled in before
 * the go-live), and the routine side - the pendencies - asks for a firm.
 */
@Component
public class MonthClosingAccess {

    static final String NOT_AVAILABLE = "error.feature.not.available";

    private final FeatureService featureService;
    private final MessageService messageService;

    public MonthClosingAccess(FeatureService featureService, MessageService messageService) {
        this.featureService = featureService;
        this.messageService = messageService;
    }

    /** For a request: 404 when the feature is off for the logged-in user. */
    public void requireEnabled() {
        if (!featureService.isEnabledForCurrentUser(FeatureKeys.MONTH_CLOSING_BOARD)) {
            throw new ResourceNotFoundException(NOT_AVAILABLE, messageService.getMessage(NOT_AVAILABLE));
        }
    }

    /** For a routine without a user (the pendencies of a company): whether the feature is on for the firm. */
    public boolean isEnabledForFirm(UUID firmId) {
        return featureService.isEnabled(FeatureKeys.MONTH_CLOSING_BOARD, FeatureContext.system(firmId));
    }
}
