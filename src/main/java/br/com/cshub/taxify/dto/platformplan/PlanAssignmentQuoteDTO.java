package br.com.cshub.taxify.dto.platformplan;

/**
 * {@code POST /platform/firms/{id}/plan/quote} (VP-RN-16): the assignment as it would be written (no id) and the
 * warnings - above the limits (the {@code PUT} would answer 409 over.limit without the acknowledgement) and a newer
 * published version than the one in the body (the quote is of the current one).
 */
public record PlanAssignmentQuoteDTO(PlanAssignmentDTO quote, Warnings warnings) {

    public record Warnings(OverLimit overLimit, boolean versionChanged) {
    }

    /** Null maxima = unlimited. */
    public record OverLimit(long companiesInUse, Integer maxCompanies, long usersInUse, Integer maxUsers) {
    }
}
