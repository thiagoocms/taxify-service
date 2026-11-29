package br.com.cshub.taxify.dto.platformplan;

/** The limits of a version (CC-RN-01a): null = unlimited. */
public record PlanLimitsDTO(Integer maxCompanies, Integer maxUsers) {
}
