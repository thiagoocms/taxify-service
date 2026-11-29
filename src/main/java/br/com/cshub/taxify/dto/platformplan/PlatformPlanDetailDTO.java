package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlanVisibility;

import java.util.List;
import java.util.UUID;

/** A plan in the console with its private firms and every version, newest first. */
public record PlatformPlanDetailDTO(UUID id,
                                    String code,
                                    String name,
                                    String description,
                                    int displayOrder,
                                    PlanVisibility visibility,
                                    boolean active,
                                    List<UUID> firmIds,
                                    List<PlanVersionDTO> versions) {
}
