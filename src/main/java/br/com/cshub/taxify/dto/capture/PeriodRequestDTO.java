package br.com.cshub.taxify.dto.capture;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One task of the period queue on {@code GET /capture-panel/period-requests}. {@code persistedNew} is not tracked per
 * task (always null); {@code failureCode} is {@code GAVE_UP} for a task given up after too many failures.
 */
public record PeriodRequestDTO(UUID requestId, UUID companyId, String month, String side, String documentType, String origin,
                               String status, String requestedBy, LocalDateTime createdAt, LocalDateTime finishedAt,
                               Integer persistedNew, String failureCode, String companyName) {
}
