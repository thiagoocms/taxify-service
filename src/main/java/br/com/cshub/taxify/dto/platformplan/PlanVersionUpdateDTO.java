package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;

import java.math.BigDecimal;
import java.util.List;

/**
 * Body of {@code PUT /platform/plans/{id}/versions/{versionId}} (CC-RN-01b, 01c, 01a). {@code modules} are codes of
 * {@code GET /platform/plans/modules} (kind MODULE); anything else is 400 {@code error.platform.plan.module.invalid}.
 */
public record PlanVersionUpdateDTO(PlanPriceStatus priceStatus,
                                   PlanPricingModel pricingModel,
                                   BigDecimal monthlyAmount,
                                   List<PlanTierDTO> tiers,
                                   Boolean annualEnabled,
                                   BigDecimal annualDiscountPercent,
                                   PlanLimitsDTO limits,
                                   List<String> modules) {
}
