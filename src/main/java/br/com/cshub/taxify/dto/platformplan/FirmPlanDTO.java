package br.com.cshub.taxify.dto.platformplan;

import java.math.BigDecimal;

/**
 * {@code GET /platform/firms/{id}/plan} (VP-RN-14, VP-RN-16): the current assignment, the usage now, whether it is
 * above the limits, the tier mismatch and whether a plan may be assigned with {@code PUT} now.
 *
 * @param notAssignableReason the error code {@code PUT} would answer ({@code assignment.status}, {@code .exempt}), or null
 * @param limitsEnforced      {@code TAXIFY_PLAN_LIMITS_ENFORCED}
 */
public record FirmPlanDTO(PlanAssignmentDTO current,
                          Usage usage,
                          OverLimit overLimit,
                          TierMismatch tierMismatch,
                          boolean assignable,
                          String notAssignableReason,
                          boolean limitsEnforced) {

    public record Usage(long companiesInUse, long usersInUse) {
    }

    /** Strictly above the current plan's limits (VP-RN-10); both false without a plan. */
    public record OverLimit(boolean companies, boolean users) {
    }

    /** VP-RN-14: the tier of the usage now, above the contracted one, and its monthly amount. */
    public record TierMismatch(int from, Integer to, BigDecimal monthlyAmount) {
    }
}
