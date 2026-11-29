package br.com.cshub.taxify.dto.feature;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * {@code GET /features/me} (ROM-RN-12): {@code key → on?} of the application for the session's user. Never the stage,
 * the list, the ceiling nor a reason. {@code revision} is the photo's (0 with the module off).
 */
public record FeatureMapDTO(String application, long revision, OffsetDateTime evaluatedAt, Map<String, Boolean> features) {
}
