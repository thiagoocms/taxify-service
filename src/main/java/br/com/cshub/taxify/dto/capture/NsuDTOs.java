package br.com.cshub.taxify.dto.capture;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** The NSU screens of the capture panel and of the platform (spec captura SIEG por NSU, section 6). */
public final class NsuDTOs {

    private NsuDTOs() {
    }

    /**
     * One company x type x side of a month in the parallel (NSU-RN-14). {@code status}: {@code MATCHING},
     * {@code NSU_MISSING} (the period mode found keys the NSU did not bring in 24 h), {@code NSU_EXTRA} or
     * {@code NOT_IN_PARALLEL} (the firm has no NSU).
     */
    public record ComparisonRow(UUID companyId, String companyName, String documentType, String side, String period,
                                long onlyPeriod, long onlyNsu, Integer providerCount, long nsuDelivered, String status) {
    }

    /** A key only one mode delivered (the key is of the user's own portfolio). */
    public record ComparisonKey(UUID documentId, String accessKey, String number, @StoredIn(StoredZone.SOURCE) LocalDateTime issueDate,
                                @StoredIn(StoredZone.RECIFE) LocalDateTime firstSeenAt) {
    }

    /** The platform's aggregate of a day - no firm, no company (NSU-RN-12). */
    public record PlatformSummary(LocalDate date, int firmsOnNsu, int firmsInParallel, long requests, long fetched,
                                  long storedNew, long unmatched, long unsupportedCfe, long skippedNsu, long discardedTooOld,
                                  long parseErrors, int gaps, int firmsCritical, int firmsAttention, int firmsFirstLoad,
                                  long readFailuresPending) {
    }

    /**
     * {@code PUT /platform/firms/{firmId}/capture-providers}: {@code mode} PERIOD or NSU; {@code parallelUntil} optional;
     * {@code parallel} optional - {@code false} with {@code mode=NSU} = NSU direct (no parallel, {@code parallelUntil}
     * stored null; it cannot come with a {@code parallelUntil}); absent or {@code true} = the behaviour without the field.
     */
    public record CaptureProviderRequest(String providerKey, String mode, LocalDate parallelUntil, Boolean parallel) {
    }

    /**
     * The firm's choice and the mode in effect today ({@code PERIOD}, {@code PARALLEL} or {@code NSU}), plus the
     * environment: {@code nsuEnabledInEnvironment} ({@code TAXIFY_SIEG_NSU_ENABLED}; off = every firm captures by period)
     * and {@code parallelDays} ({@code TAXIFY_SIEG_NSU_PARALLEL_DAYS}, the default length of the parallel).
     * Fase 2 (N2-RN-01, 02, 08): {@code parallelUntil} is the target date; {@code parallelExit} the approval (null =
     * not approved); {@code overdue} = in the parallel past the target date; {@code ready}, {@code streakDays} and
     * {@code requiredDays} = the exit criterion. N2-RN-18, 21: {@code credential} = the firm's SIEG key without the key
     * or its mask (null = never configured); {@code preconditions} = the console's checklist to turn the NSU on;
     * {@code credentialWarning} = {@code "UNVERIFIED"} on the PUT that turned the NSU on with a key not confirmed by the
     * SIEG (null otherwise, and always null on the GET).
     */
    public record CaptureProvider(UUID firmId, String providerKey, String mode, boolean enabled, LocalDate validFrom,
                                  LocalDate parallelUntil, String effectiveMode, boolean nsuEnabledInEnvironment,
                                  int parallelDays, ParallelExit parallelExit, boolean overdue, boolean ready, int streakDays,
                                  int requiredDays, Credential credential, List<Precondition> preconditions,
                                  String credentialWarning) {

        public CaptureProvider withCredentialWarning(String warning) {
            return new CaptureProvider(firmId, providerKey, mode, enabled, validFrom, parallelUntil, effectiveMode,
                    nsuEnabledInEnvironment, parallelDays, parallelExit, overdue, ready, streakDays, requiredDays, credential,
                    preconditions, warning);
        }
    }

    /**
     * The firm's SIEG key as the platform sees it (N2-RN-16a): {@code validation} {@code VALID}, {@code INVALID},
     * {@code UNVERIFIED} or null (never validated); {@code validatedAt} in Recife; {@code providerDocuments} the size of
     * the account at the validation. Never the key nor its mask.
     */
    public record Credential(boolean configured, String validation, @StoredIn(StoredZone.RECIFE) LocalDateTime validatedAt, Long providerDocuments) {
    }

    /**
     * One item of the checklist to turn the NSU on (N2-RN-21): {@code code} {@code CREDENTIAL_OK}, {@code NOT_BLOCKED},
     * {@code TERMS_ACCEPTED} or {@code HAS_SIEG_COMPANIES}.
     */
    public record Precondition(String code, boolean ok) {
    }

    /**
     * The exit criterion of a firm's parallel (N2-RN-04 to 08, spec section 6.1): the state today and the days, newest
     * first. Counts only.
     */
    public record ParallelReport(UUID firmId, String effectiveMode, LocalDate parallelUntil, boolean overdue, boolean ready,
                                 int streakDays, int requiredDays, boolean crossesMonthTurn, List<ParallelDay> days) {
    }

    /** One day of the criterion: {@code result} PASSED, FAILED or SKIPPED; {@code failingChecks} C1..C5. */
    public record ParallelDay(LocalDate checkDate, String result, ParallelChecks checks, List<String> failingChecks) {
    }

    /** The numbers of a day. {@code upToDateRatio}: 4 places, HALF_UP (null = no tick that day). */
    public record ParallelChecks(int onlyPeriod, ByType onlyPeriodByType, int countShortfall, ByType countShortfallByType,
                                 int countsMissing, int cteCountDiff, int periodEventsFound, boolean streamHealthy,
                                 BigDecimal upToDateRatio, int pendingReadFailures) {
    }

    /** A count by document type ({@code NFSE} null where it does not apply). */
    public record ByType(@JsonProperty("NFE") int nfe, @JsonProperty("NFCE") int nfce,
                         @JsonProperty("NFSE") @JsonInclude(JsonInclude.Include.NON_NULL) Integer nfse) {
    }

    /** {@code POST .../parallel-check/run}: the run is in the queue (the minute routine does it). */
    public record ParallelCheckQueued(boolean queued) {
    }

    /**
     * One firm's NSU stream in the platform console (N2-RN-39, spec 6.3): the firm's name, never a company, a CNPJ of a
     * client or a key. {@code firstLoad} null once the first load is over; {@code parallel} null outside the parallel.
     */
    public record FirmHealthView(UUID firmId, String firmName, String effectiveMode, String health, List<String> reasons,
                                 Long lagNsu, OffsetDateTime lastUpToDateAt, OffsetDateTime lastSuccessAt,
                                 int consecutiveFailures, String failureCode, String warningCode, FirstLoad firstLoad,
                                 FirmToday today, int readFailuresPending, ParallelSummary parallel) {
    }

    /** What the stream did today (counts only). */
    public record FirmToday(int requests, int fetched, int storedNew, int unmatched, int parseErrors, int skippedNsu,
                            int discardedTooOld) {
    }

    /** The exit criterion in one line, for the firm's row. */
    public record ParallelSummary(int streakDays, int requiredDays, boolean ready, boolean overdue) {
    }

    /**
     * One document of the NSU that was not read (N2-RN-29 to 33, spec 6.3): the firm's name (no company), the lot and
     * the NSU when known, the reason of the closed list and the root element (a schema name). Never any content.
     */
    public record ReadFailureView(String id, UUID firmId, String firmName, long lotFrom, long lotTo, Long nsu, String reason,
                                  String rootElement, String rootNamespace, String status, int attempts,
                                  OffsetDateTime detectedAt,
                                  OffsetDateTime lastAttemptAt, int readerVersion) {
    }

    /** {@code GET .../read-failures/summary}: how many failures of a reason, root element, root namespace and status. */
    public record ReadFailureSummaryRow(String reason, String rootElement, String rootNamespace, String status,
                                       long count) {
    }

    /** {@code POST .../read-failures/reprocess}: {@code ids} null = every open failure of the firm. */
    public record ReadFailureReprocessRequest(UUID firmId, List<String> ids) {
    }

    /** The failures marked to be tried again by the next cycle of the firm's stream. */
    public record ReadFailureReprocessQueued(int queued) {
    }

    /** The exit of the parallel (N2-RN-02): {@code approvedAt} in UTC, {@code kind} and {@code reason} of closed lists. */
    public record ParallelExit(OffsetDateTime approvedAt, String approvedBy, String kind, String reason) {
    }

    /**
     * {@code POST /platform/firms/{firmId}/capture-providers/parallel-exit}: {@code kind} {@code CRITERIA_MET} or
     * {@code OVERRIDE}; {@code reason} (closed list) required with {@code OVERRIDE}.
     */
    public record ParallelExitRequest(String kind, String reason) {
    }

    /**
     * The SIEG channel's NSU on the panel: {@code lagNsu} = provider's last NSU - cursor (of the firm). N2-RN-37, 38:
     * {@code health} (CRITICAL, ATTENTION, FIRST_LOAD_WAITING, FIRST_LOAD, OK), {@code reasons} (closed codes) and
     * {@code readFailuresPending} (open read failures, only the count) and {@code healthMessage} (the screen text of a
     * missing, refused or changed key, null otherwise).
     */
    public record PanelNsu(Long lagNsu, OffsetDateTime lastSuccessAt, Gap gap, Parallel parallel, FirstLoad firstLoad, String health,
                           List<String> reasons, int readFailuresPending, String healthMessage) {
    }

    /**
     * N2-RN-27/38: the first load in progress (null once the stream got up to date): {@code remainingNsu} = the lag,
     * {@code estimatedEndAt} at the pace of the last measured cycle (null = not measured yet).
     */
    public record FirstLoad(long remainingNsu, OffsetDateTime estimatedEndAt) {
    }

    public record Gap(Long from, Long to) {
    }

    public record Parallel(long onlyPeriod, long onlyNsu, Integer providerCount, long nsuDelivered) {
    }
}
