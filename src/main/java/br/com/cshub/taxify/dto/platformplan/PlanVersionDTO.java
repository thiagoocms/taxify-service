package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;
import br.com.cshub.taxify.enumerated.PlanVersionStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** A plan version in the console (CC-RN-01, 01a, 01b, 01c); dates in America/Recife. */
public record PlanVersionDTO(UUID id,
                             UUID planId,
                             int number,
                             PlanVersionStatus status,
                             PlanPriceStatus priceStatus,
                             PlanPricingModel pricingModel,
                             BigDecimal monthlyAmount,
                             List<PlanTierDTO> tiers,
                             boolean annualEnabled,
                             BigDecimal annualDiscountPercent,
                             PlanLimitsDTO limits,
                             List<String> modules,
                             OffsetDateTime publishedAt,
                             String publishedBy,
                             OffsetDateTime supersededAt) {
}
