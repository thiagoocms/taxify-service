package br.com.cshub.taxify.dto.feature;

import br.com.cshub.taxify.enumerated.FeatureEventType;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * One change of a feature (ROM-RN-11): {@code before}/{@code after} are objects ({@code {stage}}, {@code {killSwitch}},
 * {@code {firmCount}} / {@code {added, removed, firmCount}} with ids only). {@code createdAt} with the Recife offset.
 */
public record FeatureEventDTO(String id, FeatureEventType type, Map<String, Object> before, Map<String, Object> after,
                              String reason, String actorLogin, boolean actorOwner, OffsetDateTime createdAt) {
}
