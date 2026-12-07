package br.com.cshub.taxify.dto.capture;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import com.fasterxml.jackson.annotation.JsonInclude;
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
 *
 * <p>{@code sources} (spec 2026-12-03, SNA-RN-01): uma linha por fonte (SIEG, SEFAZ_NFE, SEFAZ_CTE, ADN) com
 * {@code TAXIFY_SYNC_NOW_ALL_SOURCES_ENABLED=true}; fora do corpo com a chave desligada (corpo de antes). Com a chave
 * ligada e o SIEG fora da fila, os campos de cima vêm nulos.
 */
public record CapturePriorityResponseDTO(UUID requestId, String status, Integer position, OffsetDateTime estimatedAt,
                                         String outcome, String reason, Nsu nsu, String month, List<Side> sides,
                                         @JsonInclude(JsonInclude.Include.NON_NULL) List<SyncNowSourceDTO> sources) {

    public CapturePriorityResponseDTO(UUID requestId, String status, Integer position, OffsetDateTime estimatedAt,
                                      String outcome, String reason, Nsu nsu, String month, List<Side> sides) {
        this(requestId, status, position, estimatedAt, outcome, reason, nsu, month, sides, null);
    }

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

    /** SNA-RN-07: the SIEG did not enter the queue (refused, waiting or not applicable) - only the sources. */
    public static CapturePriorityResponseDTO sourcesOnly(List<SyncNowSourceDTO> sources) {
        return new CapturePriorityResponseDTO(null, null, null, null, null, null, null, null, null, sources);
    }

    public CapturePriorityResponseDTO withSources(List<SyncNowSourceDTO> sources) {
        return new CapturePriorityResponseDTO(requestId, status, position, estimatedAt, outcome, reason, nsu, month, sides,
                sources);
    }

    public boolean resolvedByNsu() {
        return RESOLVED_BY_NSU.equals(outcome);
    }

    /** 200: resolved by the NSU with only the SIEG (no {@code sources}); anything else is 202. */
    public boolean completedInRequest() {
        return resolvedByNsu() && sources == null;
    }

    /** The NSU cycle run in the request: {@code status} DONE, BUSY (the cron had the stream) or FAILED. */
    public record Nsu(String status, int fetched, int storedNew, int eventsStored, Long cursorFrom, Long cursorTo,
                      boolean upToDate, long durationMs) {
    }

    /** One side of the current month: SIEG's count, the known gap, what the SIEG delivered in any mode, and the rest. */
    public record Side(String side, Integer providerTotal, Integer knownGap, Integer delivered, Integer missing,
                       @StoredIn(StoredZone.RECIFE) LocalDateTime countedAt) {
    }
}
