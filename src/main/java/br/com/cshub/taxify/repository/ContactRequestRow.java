package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.enumerated.ContactRequestStatus;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.enumerated.PlanCycle;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** A row of the contracting requests console, with the firm's, plan's and user's names read in the same query. */
public record ContactRequestRow(UUID id, UUID firmId, String firmName, String planName, PlanCycle cycle,
                                FirmSubscriptionStatus firmStatus, String requestedBy, LocalDateTime requestedAt,
                                ContactRequestStatus status, String handledBy, LocalDateTime handledAt, String note,
                                UUID planId, UUID planVersionId, Integer planVersionNumber, BigDecimal quotedAmount) {
}
