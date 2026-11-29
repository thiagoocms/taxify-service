package br.com.cshub.taxify.dto.platformplan;

import java.util.UUID;

/** {@code POST /platform/firms/{id}/plan/end} (VP-RN-08). */
public final class PlanAssignmentEndDTO {

    private PlanAssignmentEndDTO() {
    }

    /** @param reason required (up to 500) */
    public record Request(String reason, UUID expectedCurrentAssignmentId) {
    }

    public record Response(PlanAssignmentDTO ended) {
    }
}
