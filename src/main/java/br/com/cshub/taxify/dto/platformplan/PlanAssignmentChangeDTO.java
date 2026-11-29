package br.com.cshub.taxify.dto.platformplan;

/** {@code PUT /platform/firms/{id}/plan}: the new current assignment and the one it replaced (null on the first). */
public record PlanAssignmentChangeDTO(PlanAssignmentDTO current, PlanAssignmentDTO previous) {
}
