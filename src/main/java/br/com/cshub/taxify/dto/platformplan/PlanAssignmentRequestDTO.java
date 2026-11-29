package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlanCycle;

import java.time.LocalDate;
import java.util.UUID;

/**
 * The body of {@code PUT /platform/firms/{id}/plan}, of its quote and of the {@code plan} of the release (VP-RN-02 to
 * VP-RN-07, VP-RN-17).
 *
 * @param planVersionId               the published version the screen showed (another one: 409 version.changed)
 * @param cycle                       null = MONTHLY
 * @param tierFromCompanies           a tier at or above the calculated one (TIERED_BY_COMPANIES only); null = calculated
 * @param startsOn                    the commercial start; null = today (Recife)
 * @param note                        internal note of the platform (up to 500), never shown to the firm
 * @param reason                      required on a change (up to 500)
 * @param contactRequestId            the contracting request being handled (it becomes HANDLED)
 * @param expectedCurrentAssignmentId the current assignment the screen showed, or null when it showed none
 * @param acknowledgeOverLimit        true = assign even above the plan's limits (VP-RN-10)
 */
public record PlanAssignmentRequestDTO(UUID planId,
                                       UUID planVersionId,
                                       PlanCycle cycle,
                                       Integer tierFromCompanies,
                                       LocalDate startsOn,
                                       String note,
                                       String reason,
                                       UUID contactRequestId,
                                       UUID expectedCurrentAssignmentId,
                                       Boolean acknowledgeOverLimit) {

    public boolean acknowledged() {
        return Boolean.TRUE.equals(acknowledgeOverLimit);
    }
}
