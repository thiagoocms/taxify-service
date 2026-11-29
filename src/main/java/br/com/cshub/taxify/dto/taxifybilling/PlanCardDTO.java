package br.com.cshub.taxify.dto.taxifybilling;

import br.com.cshub.taxify.dto.platformplan.PlanLimitsDTO;
import br.com.cshub.taxify.dto.platformplan.PlanTierDTO;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;
import br.com.cshub.taxify.enumerated.PlanVersionStatus;
import br.com.cshub.taxify.enumerated.PlanVisibility;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A plan card of the showcase (CC-RN-03): the plan's current name and description, its version's price, limits,
 * modules (labels defined in the code, CC-RN-01a), tiers ({@code null} for FIXED), whether the usage fits and the quote
 * with its memory ({@code null} with the price TO_DEFINE or above the company limit). {@code visibility} and
 * {@code versionStatus} only in the platform's preview. {@code current}: the plan assigned to the firm now (VP-RN-15,
 * the "Seu plano" seal). {@code versionId}: the version the card shows (the one an assignment would take, the
 * {@code planVersionId} of {@code PUT /platform/firms/{id}/plan}).
 */
public record PlanCardDTO(UUID id,
                          String code,
                          String name,
                          String description,
                          int versionNumber,
                          PlanPriceStatus priceStatus,
                          PlanPricingModel pricingModel,
                          PlanLimitsDTO limits,
                          List<Module> modules,
                          List<PlanTierDTO> tiers,
                          boolean annualEnabled,
                          BigDecimal annualDiscountPercent,
                          boolean fitsUsage,
                          Quote quote,
                          @JsonInclude(JsonInclude.Include.NON_NULL) PlanVisibility visibility,
                          @JsonInclude(JsonInclude.Include.NON_NULL) PlanVersionStatus versionStatus,
                          boolean current,
                          UUID versionId) {

    public record Module(String code, String label) {
    }

    /** CC-RN-01d: the quote and its calculation memory, one line per step. */
    public record Quote(long companiesCounted, TierRange tier, BigDecimal monthlyAmount, BigDecimal annualAmount,
                        List<String> memory) {
    }

    /** {@code to} null = no ceiling. */
    public record TierRange(int from, Integer to) {
    }
}
