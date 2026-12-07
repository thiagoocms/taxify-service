package br.com.cshub.taxify.dto.capture;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * The 202 of a queued period request (NSU-RN-28): {@code requestId} is the first task's id, {@code position} the open
 * queue tasks of the firm ahead of it and {@code estimatedAt} (Recife) a rough estimate from the period mode's pace.
 */
public record PeriodRequestQueuedDTO(UUID requestId, List<PeriodRequestTaskDTO> tasks, long position, @StoredIn(StoredZone.RECIFE) LocalDateTime estimatedAt) {
}
