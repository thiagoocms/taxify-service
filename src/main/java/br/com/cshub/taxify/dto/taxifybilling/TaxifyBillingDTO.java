package br.com.cshub.taxify.dto.taxifybilling;

import br.com.cshub.taxify.enumerated.BlockedReason;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.enumerated.PlanCycle;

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
                               boolean canSubscribe) {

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
