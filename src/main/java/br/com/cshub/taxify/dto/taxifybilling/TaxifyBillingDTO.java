package br.com.cshub.taxify.dto.taxifybilling;

import br.com.cshub.taxify.dto.platformplan.FirmPlanDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentDTO;
import br.com.cshub.taxify.dto.platformplan.PlanLimitsDTO;
import br.com.cshub.taxify.enumerated.BlockedReason;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.enumerated.PlanCycle;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * {@code GET /billing-taxify} (spec 2026-11-29, CC-RN-02 to CC-RN-04): the firm's situation, whether the user may
 * contract, the payment methods foreseen, the open request and the billing data masked. {@code subscription} is always
 * null in delivery 1 (no gateway yet).
 */
public record TaxifyBillingDTO(FirmSubscriptionStatus firmStatus,
                               boolean readOnly,
                               BlockedReason blockedReason,
                               boolean isAdmin,
                               boolean checkoutEnabled,
                               List<String> methods,
                               Subscription subscription,
                               OpenContactRequest openContactRequest,
                               BillingData billingData,
                               boolean canSubscribe,
                               CurrentPlan currentPlan) {

    /**
     * The plan assigned to the firm (spec 2026-11-29-vinculo-escritorio-plano, VP-RN-15); null without one. For a
     * profile other than ADMIN the amounts and the memory arrive null (P-VP-07); the internal note never comes.
     *
     * @param planName          the plan's current name
     * @param tier              the contracted tier (null for FIXED)
     * @param monthlyEquivalent ANNUAL only: {@code cycleAmount / 12} (HALF_UP, 2), text only
     */
    public record CurrentPlan(String planName,
                              int versionNumber,
                              PlanPriceStatus priceStatus,
                              PlanCycle cycle,
                              LocalDate startsOn,
                              PlanAssignmentDTO.Range tier,
                              PlanLimitsDTO limits,
                              FirmPlanDTO.Usage usage,
                              FirmPlanDTO.OverLimit overLimit,
                              FirmPlanDTO.TierMismatch tierMismatch,
                              List<PlanAssignmentDTO.Module> modules,
                              BigDecimal cycleAmount,
                              BigDecimal monthlyAmount,
                              BigDecimal monthlyEquivalent,
                              List<String> memory,
                              boolean limitsEnforced) {
    }

    /** Delivery 2 onwards. */
    public record Subscription(UUID id, UUID planId, String planName, PlanCycle cycle, BigDecimal amount, String status,
                               LocalDate paidThrough, LocalDate cancelEffectiveOn, String scheduledPlanName) {
    }

    public record OpenContactRequest(UUID id, UUID planId, PlanCycle cycle, OffsetDateTime createdAt) {
    }

    /** @param missing the fields still empty: {@code documentNumber}, {@code billingEmail}, {@code contactPhone} */
    public record BillingData(String documentNumberMasked, String billingEmail, String contactPhoneMasked,
                              List<String> missing) {
    }
}
