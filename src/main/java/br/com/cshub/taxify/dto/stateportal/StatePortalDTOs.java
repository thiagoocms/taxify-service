package br.com.cshub.taxify.dto.stateportal;

import br.com.cshub.taxify.domain.stateportal.StatePortalImportTotals;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The bodies of {@code /integrations/state-portal/**} (spec 2026-12-04-captura-saidas-por-uf, section 6). Dates and times
 * in America/Recife, ISO 8601 with the offset.
 */
public final class StatePortalDTOs {

    private StatePortalDTOs() {
    }

    // ------------------------------------------------------------------ 6.1

    /** 6.1: the counts of the whole request, per visible company and model, and the refused files (at most 100). */
    public record ImportResult(UUID importId, int files, StatePortalImportTotals totals, List<ImportCompany> companies,
                               List<Rejection> rejections) {
    }

    public record ImportCompany(UUID companyId, String companyName, String model, int stored, int alreadyPresent,
                                LocalDate coveredUntil) {
    }

    /** {@code fileName}: the name inside the package ({@code <file>/<entry>}); {@code code}: a closed list. */
    public record Rejection(String fileName, String code) {
    }

    // ------------------------------------------------------------------ 6.2

    /** {@code collector}: PES-RN-28 (the 24 h banner and the load forecast); null with the collector off for the firm. */
    public record CoveragePage(Map<String, Long> summary, List<CoverageCompany> content, int page, int size,
                               long totalElements, CollectorStatus collector) {
    }

    /**
     * @param reason             NOT_APPLICABLE only: COMPANY_WITHOUT_UF, UF_WITHOUT_PROVIDER or UF_DISABLED
     * @param linked             the company is in the linked list (null = list never read)
     * @param pendingDays        PENDING days before today in the collector's cursor, all models (phase 1b; null when off)
     */
    public record CoverageCompany(UUID companyId, String companyName, String companyDocument, String stateRegistration,
                                  String status, @JsonInclude(JsonInclude.Include.NON_NULL) String reason,
                                  List<CoverageModel> models, @JsonInclude(JsonInclude.Include.NON_NULL) Boolean linked,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) Integer pendingDays) {
    }

    public record CoverageModel(String model, String status, LocalDate coveredFrom, LocalDate coveredUntil,
                                long daysWithoutImport, OffsetDateTime lastImportAt, int documents,
                                OffsetDateTime lastOutboundAnySourceAt,
                                @JsonInclude(JsonInclude.Include.NON_NULL) Integer pendingDays,
                                @JsonInclude(JsonInclude.Include.NON_NULL) Integer tooManyResultsDays) {
    }

    /**
     * PES-RN-28: "Última importação de saídas PE" of the firm ({@code lastImportAt}: the end of the last run with a DONE
     * day or an accepted ZIP; null = never), the yellow banner ({@code stale}: more than {@code staleHours} without
     * importing), the mode ({@code CATCH_UP} while a day before today is pending, else {@code NORMAL}) and, in catch-up,
     * the forecast. Also in {@code summary.statePortalCollector} of the capture panel.
     */
    public record CollectorStatus(OffsetDateTime lastImportAt, Long hoursAgo, boolean stale, int staleHours, String mode,
                                  CatchUp catchUp) {
    }

    // ------------------------------------------------------------------ 6.3

    public record ImportHistoryPage(List<ImportHistoryItem> content, int page, int size, long totalElements) {
    }

    public record ImportHistoryItem(UUID importId, OffsetDateTime createdAt, String userName, int files,
                                    StatePortalImportTotals totals,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) UUID collectionRunId) {
    }

    // ------------------------------------------------------------------ 6.5 to 6.11

    /**
     * @param maxRequestsPerSession null = no ceiling per session (the default): the extension goes on until the e-Fisco
     *                              session ends, within the daily quota
     */
    public record Limits(int pauseMinMs, int pauseMaxMs, boolean sessionCapEnabled, Integer maxRequestsPerSession,
                         int dailyLimit, int requestsUsedToday, int requestsLeftToday, int quotaBlock) {
    }

    public record PlanRange(LocalDate from, LocalDate to) {
    }

    /**
     * One company and model to collect; {@code stateRegistration} only digits (the NFC-e requires it). {@code discovery}:
     * the model has no history (PES-RN-21) - weekly ranges at the end of the queue; it never makes the mode CATCH_UP.
     */
    public record PlanItem(UUID companyId, String companyName, String cnpj, String stateRegistration, String model,
                           String preferredGranularity, List<PlanRange> ranges, int pendingDays, String channelStatus,
                           boolean discovery) {
    }

    public record PlanTotals(int pendingDays, int estimatedRequests) {
    }

    /** {@code intradayWindowEnabled} false (the default): the smaller rounds run 24 h; the window only applies when true. */
    public record Schedule(String mainRunAt, int intradayEveryMinutes, boolean intradayWindowEnabled, String intradayFrom,
                           String intradayTo, int catchUpEveryMinutes, String mode, String zone, String runType) {
    }

    public record CatchUp(int pendingDays, int estimatedRequests, LocalDate estimatedFinishDate) {
    }

    public record CollectionPlan(UUID collectionRunId, String phase, Limits limits, OffsetDateTime linkedListReadAt,
                                 List<PlanItem> items, PlanTotals totals, Schedule schedule, CatchUp catchUp,
                                 Map<String, Integer> skipped) {
    }

    /** 6.6: {@code requested} (a block, at most the configured one) and the requests used since the last call. */
    public record QuotaRequest(Integer requested, Integer usedSinceLast) {
    }

    /**
     * 6.6: what was granted (possibly less than asked, or 0) and the consumption, for the progress panel.
     *
     * @param requestsLeftSession null = no ceiling per session
     */
    public record QuotaResponse(int granted, int requestsLeftToday, Integer requestsLeftSession, int requestsUsedToday,
                                int dailyLimit, int requestsUsedRun) {
    }

    public record MissingKeysRequest(UUID companyId, String model, List<String> keys) {
    }

    public record MissingKeysResponse(List<String> missing, int alreadyPresent) {
    }

    public record DaysRequest(UUID companyId, String model, LocalDate from, LocalDate to, String status, String granularity,
                              Integer listed) {
    }

    public record DaysResponse(int days, String status) {
    }

    public record FinishRequest(String stopReason, Integer httpStatus, Integer captchas, Integer requests, Integer queries,
                                Integer pages, Integer downloads, Integer skippedTooMany, Integer unusedQuota,
                                String extensionVersion) {
    }

    /** A run of the collector (6.7 answer and the history). */
    public record CollectionRun(UUID collectionRunId, String status, String phase, String mode, String runType,
                                String stopReason, Integer httpStatus, String userName, OffsetDateTime startedAt,
                                OffsetDateTime heartbeatAt, OffsetDateTime finishedAt, int requests, int granted,
                                int captchas, int queries, int pages, int downloads, int skippedTooMany, int daysDone,
                                int zipsAccepted, int importFailures, StatePortalImportTotals importTotals) {
    }

    public record CollectionRunPage(List<CollectionRun> content, int page, int size, long totalElements) {
    }

    // ------------------------------------------------------------------ 6.8

    public record LinkedList(OffsetDateTime readAt, String status, String code, int matchedCount, int unmatchedCount,
                             List<LinkedCompany> companies) {
    }

    public record LinkedCompany(UUID companyId, String companyName, boolean linked) {
    }

    public record RefreshResponse(String status) {
    }

    // ------------------------------------------------------------------ session telemetry

    /**
     * The extension's measure of one e-Fisco session ({@code POST /{uf}/session-stats}): instants, counts and a closed
     * end reason; no customer data, no session secret. {@code minDurationMs}/{@code maxDurationMs} are informative (the
     * backend recomputes them from the instants); {@code collectionRunId} is optional.
     */
    public record SessionTelemetryRequest(UUID collectionRunId, OffsetDateTime sessionStartedAt, OffsetDateTime firstOkAt,
                                          OffsetDateTime lastOkAt, OffsetDateTime endedDetectedAt, String endReason,
                                          Integer requestsOk, Long maxIdleMs, Long idleBeforeEndMs, Long minDurationMs,
                                          Long maxDurationMs, String extensionVersion) {
    }

    /** {@code POST /{uf}/collector-token}: the collector's own token (restricted scope, revocable) and its expiry. */
    public record CollectorToken(String token, OffsetDateTime expiresAt) {
    }

    public record SessionTelemetryCreated(UUID id) {
    }

    /**
     * The duration of the e-Fisco sessions as an interval: minimum = last OK − start, maximum = end detected − start
     * (seconds), the count per end reason and the kind of expiry (IDLE ~X min after the last request, ABSOLUTE ~Y min
     * after the start, or INSUFFICIENT_DATA under 10 ended sessions).
     */
    public record SessionTelemetrySummary(int sessions, LocalDate from, Percentiles durationMinSeconds,
                                          Percentiles durationMaxSeconds, Map<String, Long> byEndReason, Expiry expiry) {
    }

    public record Percentiles(Long median, Long p90) {
    }

    public record Expiry(String kind, Long estimateMinutes, Double idleSpread, Double durationSpread, int sessions) {
    }
}
