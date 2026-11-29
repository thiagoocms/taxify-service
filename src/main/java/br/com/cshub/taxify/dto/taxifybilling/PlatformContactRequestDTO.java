package br.com.cshub.taxify.dto.taxifybilling;

import br.com.cshub.taxify.enumerated.ContactRequestStatus;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.enumerated.PlanCycle;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * A contracting request in the platform console (CC-RN-04, CC-RN-22); {@code requestedBy} is the ADMIN's name. The plan,
 * the version and the amount quoted when it was asked (VP-RN-17: "pedido na versão 1, vigente é a 2").
 */
public record PlatformContactRequestDTO(UUID id,
                                        UUID firmId,
                                        String firmName,
                                        String planName,
                                        PlanCycle cycle,
                                        FirmSubscriptionStatus firmStatus,
                                        String requestedBy,
                                        OffsetDateTime createdAt,
                                        ContactRequestStatus status,
                                        String handledBy,
                                        OffsetDateTime handledAt,
                                        String note,
                                        UUID planId,
                                        UUID planVersionId,
                                        Integer planVersionNumber,
                                        BigDecimal quotedAmount) {

    /** Body of {@code POST /platform/billing/contact-requests/{id}/handle}: a short note, up to 300. */
    public record Handle(String note) {
    }
}
