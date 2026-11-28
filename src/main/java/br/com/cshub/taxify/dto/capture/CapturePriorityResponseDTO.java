package br.com.cshub.taxify.dto.capture;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Resposta do "Sincronizar agora" (CP-RN-15, NSU-RN-27). 202 {@code QUEUED}: {@code requestId}, {@code status},
 * {@code position} (0 = a próxima; a tela mostra somando 1) e {@code estimatedAt} (Recife, com o fuso) como antes, mais
 * {@code reason} ({@code MISSING}, {@code COUNT_STALE}, {@code NSU_UNAVAILABLE}, {@code NSU_NOT_ENABLED}). 200
 * {@code RESOLVED_BY_NSU}: sem pedido na fila ({@code requestId}, {@code status}, {@code position} e
 * {@code estimatedAt} nulos). {@code nsu}: o ciclo do NSU feito na requisição (nulo sem NSU); {@code month}/{@code sides}:
 * a falta do mês corrente por lado (nulos sem NSU). Campos novos são aditivos: quem só lê os quatro de antes segue igual.
 */
public record CapturePriorityResponseDTO(UUID requestId, String status, Integer position, OffsetDateTime estimatedAt,
                                         String outcome, String reason, Nsu nsu, String month, List<Side> sides) {

    public static final String QUEUED = "QUEUED";
    public static final String RESOLVED_BY_NSU = "RESOLVED_BY_NSU";

    /** The 202 of before, with the outcome {@code QUEUED} and no NSU. */
    public CapturePriorityResponseDTO(UUID requestId, String status, int position, OffsetDateTime estimatedAt) {
        this(requestId, status, position, estimatedAt, QUEUED, null, null, null, null);
    }

    public CapturePriorityResponseDTO withNsu(String reason, Nsu nsu, String month, List<Side> sides) {
        return new CapturePriorityResponseDTO(requestId, status, position, estimatedAt, QUEUED, reason, nsu, month, sides);
    }

    public static CapturePriorityResponseDTO resolved(Nsu nsu, String month, List<Side> sides) {
        return new CapturePriorityResponseDTO(null, null, null, null, RESOLVED_BY_NSU, null, nsu, month, sides);
    }

    public boolean resolvedByNsu() {
        return RESOLVED_BY_NSU.equals(outcome);
    }

    /** The NSU cycle run in the request: {@code status} DONE, BUSY (the cron had the stream) or FAILED. */
    public record Nsu(String status, int fetched, int storedNew, int eventsStored, Long cursorFrom, Long cursorTo,
                      boolean upToDate, long durationMs) {
    }

    /** One side of the current month: SIEG's count, the known gap, what the SIEG delivered in any mode, and the rest. */
    public record Side(String side, Integer providerTotal, Integer knownGap, Integer delivered, Integer missing,
                       LocalDateTime countedAt) {
    }
}
