package br.com.cshub.taxify.dto.capture;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Uma empresa no painel da captura (CP-RN-09). Nunca traz o CNPJ: só o número do estabelecimento ({@code 0001}).
 * {@code firmId}/{@code firmName} só na visão da plataforma. {@code stages}, {@code lastDocuments},
 * {@code recoveringMonths} e {@code memory} só no detalhe ({@code GET .../companies/{id}}); nulos na lista.
 */
public record CaptureCompanyDTO(UUID companyId, String companyName, String establishment, boolean active,
                                UUID firmId, String firmName,
                                String status, String statusReason,
                                Channels channels,
                                LastFailure lastFailure,
                                List<Stage> stages,
                                LastDocuments lastDocuments,
                                List<String> recoveringMonths,
                                Memory memory,
                                Completeness completeness) {

    /** {@code SEFAZ_CTE}: the CT-e of the SEFAZ (CTD-RN-21, additive) - the same {@link Direct}. */
    public record Channels(@JsonProperty("SIEG") Sieg sieg, @JsonProperty("SEFAZ") Direct sefaz,
                           @JsonProperty("ADN") Direct adn, @JsonProperty("SEFAZ_CTE") Direct sefazCte,
                           @JsonProperty("STATE_PORTAL") @JsonInclude(JsonInclude.Include.NON_NULL) StatePortal statePortal) {

        public Channels(Sieg sieg, Direct sefaz, Direct adn, Direct sefazCte) {
            this(sieg, sefaz, adn, sefazCte, null);
        }
    }

    /**
     * The state portal channel (spec 2026-12-04, 6.4), only with the import on for the firm: {@code status} NEVER_IMPORTED,
     * STALE, COVERED, NO_RECENT_EMISSION, NOT_LINKED or NOT_APPLICABLE (then {@code reason}); {@code mode} ASSISTED.
     */
    public record StatePortal(String status, String reason, String providerKey, String mode, LocalDate coveredUntil,
                              Long daysWithoutImport) {
    }

    /**
     * @param queuePosition       posição na fila (0 = a próxima); com pedido aberto, a posição na fila de prioridade
     * @param nextAttemptEstimate estimativa da próxima tentativa
     */
    /**
     * {@code mode} (captura SIEG por NSU, section 6, additive): {@code PERIOD}, {@code PARALLEL} or {@code NSU}; with the
     * NSU, {@code nsu} carries the firm's lag ({@code lagNsu}, the same on every company of the firm), the last success,
     * the last gap and, in the detail only, the parallel of the company in the current month (null otherwise).
     */
    public record Sieg(String status, String reason, OffsetDateTime lastAttemptAt, OffsetDateTime verifiedAt,
                       Integer queuePosition, OffsetDateTime nextAttemptEstimate, Side received, Side issued,
                       EventsCheckedOn eventsCheckedOn, LocalDate serviceInvoicesCheckedOn, Priority priorityRequest,
                       String mode, NsuDTOs.PanelNsu nsu, Freshness freshness) {
    }

    /**
     * What the SIEG "late" was measured against (spec 2026-12-02; null with {@code TAXIFY_CAPTURE_PANEL_LATE_BY_CAPTURE_ENABLED=false}).
     * {@code basis}: {@code NSU} or {@code PERIOD}. {@code limitHours}: with {@code PERIOD} the limit of the period's verification
     * (follows the queue's lap); with {@code NSU} the ceiling of the SIEG total's check, null when the count is not expected.
     * {@code countedAgoHours}: whole hours since the full verification (null = never). {@code info}: informative text, never
     * changes the situation (null = nothing to say).
     */
    public record Freshness(String basis, Integer limitHours, Integer countedAgoHours, String info) {
    }

    /**
     * Um lado (recebidas ou emitidas). {@code imported} é "no Taxify (qualquer origem)" - a contagem do RN-09 da
     * captura; {@code month} é o mês a que os contadores se referem.
     */
    /**
     * One SIEG side of the window. {@code imported}: the notes SIEG itself delivered (B1) - with {@code totalSieg} they
     * make {@code missing} and the situation; {@code storedAnySource}: the side's notes of the window in Taxify from any
     * source (SIEG, SEFAZ, upload) at the same check - shown next to them; null until the side's first check after V85.
     * Completeness (spec 2026-11-30, null with {@code TAXIFY_CAPTURE_PANEL_COMPLETENESS_ENABLED=false}): {@code present} the
     * side's NF-e of the window from any origin (what {@code missing} and the situation use then); {@code siegDelivered}
     * what SIEG delivered by period and NSU (detail only); {@code storedAnySource} is obsolete (equal to {@code present}).
     */
    public record Side(int imported, Integer totalSieg, LocalDate from, LocalDate to, OffsetDateTime checkedAt, String month,
                       Integer missing, PreviousMonth previousMonth, String memory, Integer storedAnySource, Integer present,
                       Integer siegDelivered) {
    }

    public record PreviousMonth(String month, Integer imported, Integer totalSieg, Integer missing, String memory,
                                Integer present) {
    }

    public record EventsCheckedOn(LocalDate received, LocalDate issued) {
    }

    /**
     * Pedido de "Sincronizar agora" em aberto. {@code requestedByName}: nome de quem pediu, só para quem é do mesmo
     * escritório (null quando pedido pela plataforma ou visto de fora); {@code requestedByLabel}: o texto pronto ("Pedido
     * por {nome} às {HH:mm}" / "Pedido pela CS Hub às {HH:mm}"). {@code position} começa em 0.
     */
    public record Priority(UUID requestId, String status, OffsetDateTime requestedAt, String requestedByName,
                           boolean requestedByPlatform, int position, OffsetDateTime estimatedAt, String requestedByLabel) {
    }

    /** SEFAZ ou ADN. {@code failureCode}/{@code failureMessage} quando COM_ERRO. Nunca o {@code last_detail}. */
    public record Direct(String status, String reason, OffsetDateTime lastRunAt, String lastStatus, OffsetDateTime nextQueryAt,
                         Certificate certificate, String failureCode, String failureMessage) {
    }

    /** {@code expiringSoon}: vence nos próximos 30 dias; {@code warning}: o texto "vence em dd/MM/aaaa". */
    public record Certificate(boolean present, boolean fromHeadOffice, LocalDate validUntil, boolean expired,
                              boolean expiringSoon, String warning) {
    }

    /**
     * @param explainsStatus a falha aberta cuja mensagem já é o {@code statusReason} da empresa: a lista mostra o texto uma
     *                       vez só (o front esconde {@code message} quando true)
     */
    public record LastFailure(String stage, OffsetDateTime at, String code, String providerStatus, String message,
                              boolean resolved, int consecutiveFailures, OffsetDateTime lastSuccessAt, String memory,
                              boolean explainsStatus) {
    }

    /** As memórias prontas do detalhe (CP-RN-09): fila, verificação completa e recuperação. */
    public record Memory(String queue, String verification, String recovery) {
    }

    /** Última nota gravada por tipo e origem ({@code created_date}); null = "Nunca". */
    public record LastDocuments(Nfe nfe, Nfse nfse, Cte cte) {
    }

    /** The last CT-e stored by origin (CTD-RN-21): SIEG, SEFAZ_DFE (the SEFAZ distribution) and UPLOAD. */
    public record Cte(@JsonProperty("SIEG") OffsetDateTime sieg, @JsonProperty("SEFAZ_DFE") OffsetDateTime sefazDfe,
                      @JsonProperty("UPLOAD") OffsetDateTime upload) {
    }

    public record Nfe(@JsonProperty("SIEG") OffsetDateTime sieg, @JsonProperty("SEFAZ_DIST") OffsetDateTime sefazDist,
                      @JsonProperty("UPLOAD") OffsetDateTime upload) {
    }

    public record Nfse(@JsonProperty("SIEG") OffsetDateTime sieg, @JsonProperty("ADN") OffsetDateTime adn,
                       @JsonProperty("UPLOAD") OffsetDateTime upload) {
    }

    /**
     * "Everything of this company is in Taxify?" (spec 2026-11-30, CMP-RN-04 to 10). {@code status}: COMPLETE, MISSING,
     * NOT_GUARANTEED or NO_REFERENCE; {@code text}: the sentence ready; {@code rows}: the matrix (detail only, null in the list);
     * {@code countedAt}: when the numbers were counted - the list reads counters up to about 5 minutes old (null = counted now; the
     * detail always counts now).
     */
    public record Completeness(String status, String text, int missingTotal, List<Signal> signals, List<Row> rows,
                               OffsetDateTime countedAt) {
    }

    /** A channel without a total that may still be hiding notes: {@code channel} SIEG_NSU, SEFAZ, SEFAZ_CTE; {@code signal} GAP... */
    public record Signal(String channel, String signal, String text) {
    }

    /**
     * One line of the matrix. {@code side}: RECEIVED, ISSUED, BOTH (CT-e and NFS-e) or OTHER_ROLES (informative: only
     * {@code present}); {@code month}: yyyy-MM; {@code reference} and {@code reason} are mutually exclusive; {@code missing} and
     * {@code status} are null on OTHER_ROLES; {@code siegDelivered} and {@code notice} only on the NF-e lines.
     */
    public record Row(String type, String side, String month, LocalDate windowFrom, LocalDate windowTo, Integer present,
                      Reference reference, Integer missing, String status, String reason, List<OriginCount> bySource,
                      Integer siegDelivered, String notice, boolean referenceStale, String memory) {
    }

    public record Reference(String source, int total, OffsetDateTime countedAt) {
    }

    /** CMP-RN-13: {@code source} SIEG_PERIOD, SIEG_NSU, SEFAZ, ADN, UPLOAD or OTHER; only those with {@code count > 0}. */
    public record OriginCount(String source, int count) {
    }

    public record Stage(String stage, String lastOutcome, OffsetDateTime lastOutcomeAt, OffsetDateTime lastSuccessAt,
                        OffsetDateTime lastFailureAt, String failureCode, String providerStatus, String failureMessage,
                        boolean resolved, int consecutiveFailures, String warningCode, Integer warningCount,
                        String warningMessage, String memory) {
    }
}
