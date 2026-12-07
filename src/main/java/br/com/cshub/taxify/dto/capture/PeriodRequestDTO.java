package br.com.cshub.taxify.dto.capture;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One task of the period queue on {@code GET /capture-panel/period-requests}. {@code persistedNew} is not tracked per
 * task (always null); {@code failureCode} is {@code GAVE_UP} for a task given up after too many failures.
 */
public record PeriodRequestDTO(UUID requestId, UUID companyId, String month, String side, String documentType, String origin,
                               String status, String requestedBy, @StoredIn(StoredZone.UTC) LocalDateTime createdAt, @StoredIn(StoredZone.RECIFE) LocalDateTime finishedAt,
                               Integer persistedNew, String failureCode, String companyName) {
}
