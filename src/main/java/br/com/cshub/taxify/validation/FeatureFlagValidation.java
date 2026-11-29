package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.enumerated.FeatureOwnerAction;
import br.com.cshub.taxify.enumerated.FeatureStage;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.FeatureFlagFirmRepository;
import br.com.cshub.taxify.service.feature.FeatureCatalog;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The input rules and error codes of the features (spec 2026-11-29-rollout-funcionalidades-mvp, section 6.3). The
 * extra fields go at the top of the error body ({@code min}/{@code max}, {@code action}, {@code currentVersion},
 * {@code invalidFirmIds}).
 */
@Component
public class FeatureFlagValidation {

    public static final String APPLICATION_INVALID = "error.feature.application.invalid";
    public static final String NOT_FOUND = "error.feature.flag.not.found";
    public static final String STAGE_INVALID = "error.feature.flag.stage.invalid";
    public static final String REASON_REQUIRED = "error.feature.flag.reason.required";
    public static final String OWNER_REQUIRED = "error.feature.flag.owner.required";
    public static final String CONCURRENT_UPDATE = "error.feature.flag.concurrent.update";
    public static final String FIRMS_INVALID = "error.feature.flag.firms.invalid";
    public static final String FIRMS_LIMIT = "error.feature.flag.firms.limit";
    public static final String MODULE_DISABLED = "error.feature.module.disabled";
    public static final String FEATURE_DISABLED = "error.feature.disabled";
    public static final String DEFAULT_APPLICATION = "taxify";
    public static final int REASON_MIN = 10;
    public static final int REASON_MAX = 500;
    public static final int FIRMS_MAX = 500;

    private final FeatureCatalog catalog;
    private final FeatureFlagFirmRepository firmRepository;
    private final MessageService messageService;

    public FeatureFlagValidation(FeatureCatalog catalog, FeatureFlagFirmRepository firmRepository,
                                 MessageService messageService) {
        this.catalog = catalog;
        this.firmRepository = firmRepository;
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

    /** A stage filter or a new stage: unknown or empty = 400 (the filter accepts empty = any). */
    public FeatureStage checkStage(String stage) {
        return FeatureStage.parse(stage)
                .orElseThrow(() -> new BadRequestException(STAGE_INVALID, messageService.getMessage(STAGE_INVALID)));
    }

    /** ROM-RN-11: 10 to 500 characters once trimmed. */
    public String checkReason(String reason) {
        String value = reason == null ? "" : reason.strip();
        if (value.length() < REASON_MIN || value.length() > REASON_MAX) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("min", REASON_MIN);
            extras.put("max", REASON_MAX);
            throw new BadRequestException(REASON_REQUIRED, messageService.getMessage(REASON_REQUIRED), extras);
        }
        return value;
    }

    /** {@code active} of the kill switch is required (a missing one never releases it by accident). */
    public boolean checkActive(Boolean active) {
        if (active == null) {
            throw new BadRequestException(BadRequestException.DEFAULT_CODE,
                    messageService.getMessage(BadRequestException.DEFAULT_CODE));
        }
        return active;
    }

    /**
     * ROM-RN-13: at most 500 firms, every one existing and not deleted (one query). The ids at fault go in
     * {@code invalidFirmIds}, in the order sent. A missing list or a null id is invalid too.
     */
    public Set<UUID> checkFirms(List<UUID> firmIds) {
        if (firmIds == null) {
            throw firmsInvalid(List.of());
        }
        if (firmIds.stream().anyMatch(Objects::isNull)) {
            throw firmsInvalid(firmIds.stream().filter(Objects::isNull).map(id -> (String) null).toList());
        }
        Set<UUID> wanted = new LinkedHashSet<>(firmIds);
        if (wanted.size() > FIRMS_MAX) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("max", FIRMS_MAX);
            throw new BadRequestException(FIRMS_LIMIT, messageService.getMessage(FIRMS_LIMIT), extras);
        }
        Set<UUID> existing = firmRepository.existingFirms(wanted);
        List<String> invalid = wanted.stream().filter(id -> !existing.contains(id)).map(UUID::toString).toList();
        if (!invalid.isEmpty()) {
            throw firmsInvalid(invalid);
        }
        return wanted;
    }

    public ResourceNotFoundException notFound() {
        return new ResourceNotFoundException(NOT_FOUND, messageService.getMessage(NOT_FOUND));
    }

    public ConflictException moduleDisabled() {
        return new ConflictException(MODULE_DISABLED, messageService.getMessage(MODULE_DISABLED));
    }

    public ConflictException concurrentUpdate(long currentVersion) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("currentVersion", currentVersion);
        return new ConflictException(CONCURRENT_UPDATE, messageService.getMessage(CONCURRENT_UPDATE), extras);
    }

    public ForbiddenException ownerRequired(FeatureOwnerAction action) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("action", action.name());
        return new ForbiddenException(OWNER_REQUIRED, messageService.getMessage(OWNER_REQUIRED), extras);
    }

    /** ROM-RN-07: the route of a feature that is off - 404, never 403 (it doesn't reveal that the feature exists). */
    public ResourceNotFoundException featureDisabled() {
        return new ResourceNotFoundException(FEATURE_DISABLED, messageService.getMessage(FEATURE_DISABLED));
    }

    private BadRequestException firmsInvalid(List<String> ids) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("invalidFirmIds", ids);
        return new BadRequestException(FIRMS_INVALID, messageService.getMessage(FIRMS_INVALID), extras);
    }
}
