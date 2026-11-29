package br.com.cshub.taxify.enumerated;

/**
 * Billing period of a Taxify plan (CC-RN-01c): MONTHLY always, ANNUAL when the version enables it. Not
 * {@link BillingCycle}, which is the period of the firm's own fee plans (Plano de honorário).
 */
public enum PlanCycle {
    MONTHLY,
    ANNUAL
}
