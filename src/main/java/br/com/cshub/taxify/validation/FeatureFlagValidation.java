package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.service.feature.FeatureCatalog;
import org.springframework.stereotype.Component;

/**
 * The input rules and error codes of the features (spec 2026-11-29-rollout-funcionalidades-mvp, section 6.3).
 */
@Component
public class FeatureFlagValidation {

    public static final String APPLICATION_INVALID = "error.feature.application.invalid";
    public static final String DEFAULT_APPLICATION = "taxify";

    private final FeatureCatalog catalog;
    private final MessageService messageService;

    public FeatureFlagValidation(FeatureCatalog catalog, MessageService messageService) {
        this.catalog = catalog;
        this.messageService = messageService;
    }

    /** {@code application} of {@code /features/me}: optional ({@code taxify}); unknown = 400. */
    public String checkApplication(String application) {
        String value = application == null || application.isBlank() ? DEFAULT_APPLICATION : application.strip();
        if (!catalog.isKnownApplication(value)) {
            throw new BadRequestException(APPLICATION_INVALID, messageService.getMessage(APPLICATION_INVALID));
        }
        return value;
    }
}
