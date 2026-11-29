package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlatformPlanEventType;

import java.time.OffsetDateTime;
import java.util.Map;

/** A line of the plan's history (CC-RN-01e); before and after as written, amounts as text. */
public record PlanEventDTO(PlatformPlanEventType type,
                           Integer versionNumber,
                           String actor,
                           String reason,
                           Map<String, Object> before,
                           Map<String, Object> after,
                           OffsetDateTime createdAt) {
}
