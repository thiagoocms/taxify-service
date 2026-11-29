package br.com.cshub.taxify.dto.platformplan;

import java.util.List;
import java.util.UUID;

/** The complete list of firms a PRIVATE plan is offered to ({@code PUT /platform/plans/{id}/firms}). */
public record PlanFirmsDTO(List<UUID> firmIds) {
}
