package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.dto.feature.FeatureMapDTO;
import br.com.cshub.taxify.validation.FeatureFlagValidation;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

/**
 * {@code GET /features/me} (ROM-RN-12): the map of the session's features, evaluated with the user's own firm (never
 * one from the request, ROM-RN-06). No query with the module off; with it on, the user (once per request) and the
 * instance's photo.
 */
@Service
public class FeatureMapService {

    private final FeatureService featureService;
    private final FeatureFlagValidation validation;
    private final Clock clock;

    public FeatureMapService(FeatureService featureService, FeatureFlagValidation validation, Clock clock) {
        this.featureService = featureService;
        this.validation = validation;
        this.clock = clock;
    }

    public FeatureMapDTO mine(String application) {
        String app = validation.checkApplication(application);
        return new FeatureMapDTO(app, featureService.revision(), OffsetDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS),
                featureService.evaluateAll(app, featureService.currentContext()));
    }
}
