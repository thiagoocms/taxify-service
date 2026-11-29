package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlanVisibility;

import java.util.UUID;

/**
 * The plan's own fields in the console (CC-RN-01): the body of {@code POST /platform/plans} ({@code code, name,
 * description, displayOrder, visibility}) and of {@code PUT /platform/plans/{id}} ({@code name, description,
 * displayOrder, visibility, active} - the code never changes and is ignored there).
 */
public record PlatformPlanDTO(UUID id,
                              String code,
                              String name,
                              String description,
                              Integer displayOrder,
                              PlanVisibility visibility,
                              Boolean active) {
}
