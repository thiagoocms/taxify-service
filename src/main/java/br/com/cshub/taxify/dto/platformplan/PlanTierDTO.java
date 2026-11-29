package br.com.cshub.taxify.dto.platformplan;

import java.math.BigDecimal;

/** A tier of TIERED_BY_COMPANIES (CC-RN-01b): {@code toCompanies} null = no ceiling. */
public record PlanTierDTO(Integer fromCompanies, Integer toCompanies, BigDecimal monthlyAmount) {
}
