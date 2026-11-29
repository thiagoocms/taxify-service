package br.com.cshub.taxify.enumerated;

/**
 * Why an assignment stopped being the current one (VP-RN-07, VP-RN-08): replaced by another, ended by the platform,
 * or closed by the conversion to trial or the cancellation of the firm.
 */
public enum PlanAssignmentEndReason {
    REPLACED,
    ENDED,
    CONVERTED_TO_TRIAL,
    CANCELED
}
