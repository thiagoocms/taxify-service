package br.com.cshub.taxify.enumerated;

/**
 * What an assignment of a plan to a firm changed (VP-RN-07), informative only: the first one, another plan, a newer
 * published version of the same plan (the explicit migration of P-CC-16), another tier or another cycle.
 */
public enum PlanAssignmentKind {
    INITIAL,
    PLAN_CHANGE,
    VERSION_MIGRATION,
    TIER_CHANGE,
    CYCLE_CHANGE
}
