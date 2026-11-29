package br.com.cshub.taxify.dto.firmaccess;

import br.com.cshub.taxify.enumerated.PlanLimitSource;

/**
 * The firm's limits and usage (F1-RN-10a, VP-RN-09): {@code companiesInUse >= maxCompanies} disables "Nova empresa"
 * when {@code limitsEnforced}; the same for users.
 *
 * @param planName       "Teste grátis" (TRIAL) or the plan's current name (PLAN)
 * @param maxCompanies   null = unlimited (a plan without MAX_COMPANIES)
 * @param maxUsers       null = unlimited
 * @param limitSource    TRIAL or PLAN
 * @param limitsEnforced TRIAL: always; PLAN: {@code TAXIFY_PLAN_LIMITS_ENFORCED} (off = warning only)
 */
public record FirmAccessLimitsDTO(String planName, Integer maxCompanies, long companiesInUse, Integer maxUsers,
                                  long usersInUse, PlanLimitSource limitSource, boolean limitsEnforced) {
}
