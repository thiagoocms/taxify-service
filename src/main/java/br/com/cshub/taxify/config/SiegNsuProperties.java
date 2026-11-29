package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The SIEG capture by NSU (spec 2026-11-27-captura-sieg-nsu, section 8). Off by default ({@code TAXIFY_SIEG_NSU_ENABLED});
 * even on, it only runs for the firms with the NSU row in {@code firm_capture_providers}.
 */
@Component
@ConfigurationProperties(prefix = "taxify.sieg-nsu")
public class SiegNsuProperties {

    /** TAXIFY_SIEG_NSU_ENABLED */
    private boolean enabled = false;
    /** TAXIFY_SIEG_NSU_CRON (America/Recife) */
    private String cron = "0 */5 * * * *";
    /** TAXIFY_SIEG_NSU_BATCH_SIZE - at most 50 (the provider's batch). */
    private int batchSize = 50;
    /** TAXIFY_SIEG_NSU_BATCH_PER_MINUTE (official 60) */
    private int batchPerMinute = 50;
    /** TAXIFY_SIEG_NSU_SINGLE_PER_MINUTE (official 3,000) */
    private int singlePerMinute = 300;
    /** TAXIFY_SIEG_NSU_RANGE_PER_MINUTE */
    private int rangePerMinute = 10;
    /** TAXIFY_SIEG_NSU_RANGE_CHECK_MINUTES */
    private int rangeCheckMinutes = 15;
    /** TAXIFY_SIEG_NSU_TICK_BUDGET_SECONDS */
    private int tickBudgetSeconds = 60;
    /** TAXIFY_SIEG_NSU_LEASE_SECONDS */
    private int leaseSeconds = 300;
    /**
     * TAXIFY_SIEG_NSU_MAX_RETRIES: the reconsultas of an NSU not delivered before it expires and the ticks a wholly empty
     * batch is held (NSU-RN-10), and the store failures of a batch in a row before it is isolated (NSU-RN-08).
     */
    private int maxRetries = 5;
    /** TAXIFY_SIEG_NSU_START_MONTHS_BACK (1 = current + previous) */
    private int startMonthsBack = 1;
    /** TAXIFY_SIEG_NSU_SYNC_NOW_BUDGET_SECONDS */
    private int syncNowBudgetSeconds = 15;
    /** TAXIFY_SIEG_SYNC_NOW_COUNT_MAX_AGE_MINUTES */
    private int syncNowCountMaxAgeMinutes = 60;
    /** TAXIFY_SIEG_NSU_START_MARGIN_DAYS */
    private int startMarginDays = 1;
    /** TAXIFY_SIEG_NSU_START_MARGIN_MIN */
    private long startMarginMin = 2000;
    /** TAXIFY_SIEG_NSU_SEARCH_PROBE_LIMIT */
    private int searchProbeLimit = 10;
    /** TAXIFY_SIEG_NSU_PARALLEL_DAYS */
    private int parallelDays = 30;
    /** Retries of a 429 in a row before the tick stops (each with the 1, 2, 4... s backoff). */
    private int rateLimitedRetries = 4;
    /**
     * TAXIFY_SIEG_NSU_EXIT_REQUIRED_DAYS: the days in a row the exit criterion must pass for the firms other than the
     * platform's (N2-RN-08, N2-RN-24); the platform firm (CS Hub) always needs 30 (NSU-RN-14).
     */
    private int exitRequiredDays = 30;
    /**
     * TAXIFY_SIEG_NSU_LOCK_WAIT_CYCLES_TO_FAIL: cycles in a row whose batches waited on a row lock without moving the
     * cursor before the stream is a failure (STORE_FAILED, consecutive failures).
     */
    private int lockWaitCyclesToFail = 3;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getCron() {
        return cron;
    }

    public void setCron(String cron) {
        this.cron = cron;
    }

    public int getBatchSize() {
        return Math.max(1, Math.min(50, batchSize));
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public int getBatchPerMinute() {
        return batchPerMinute;
    }

    public void setBatchPerMinute(int batchPerMinute) {
        this.batchPerMinute = batchPerMinute;
    }

    public int getSinglePerMinute() {
        return singlePerMinute;
    }

    public void setSinglePerMinute(int singlePerMinute) {
        this.singlePerMinute = singlePerMinute;
    }

    public int getRangePerMinute() {
        return rangePerMinute;
    }

    public void setRangePerMinute(int rangePerMinute) {
        this.rangePerMinute = rangePerMinute;
    }

    public int getRangeCheckMinutes() {
        return rangeCheckMinutes;
    }

    public void setRangeCheckMinutes(int rangeCheckMinutes) {
        this.rangeCheckMinutes = rangeCheckMinutes;
    }

    public int getTickBudgetSeconds() {
        return tickBudgetSeconds;
    }

    public void setTickBudgetSeconds(int tickBudgetSeconds) {
        this.tickBudgetSeconds = tickBudgetSeconds;
    }

    public int getLeaseSeconds() {
        return leaseSeconds;
    }

    public void setLeaseSeconds(int leaseSeconds) {
        this.leaseSeconds = leaseSeconds;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    public int getStartMonthsBack() {
        return startMonthsBack;
    }

    public void setStartMonthsBack(int startMonthsBack) {
        this.startMonthsBack = startMonthsBack;
    }

    public int getSyncNowBudgetSeconds() {
        return syncNowBudgetSeconds;
    }

    public void setSyncNowBudgetSeconds(int syncNowBudgetSeconds) {
        this.syncNowBudgetSeconds = syncNowBudgetSeconds;
    }

    public int getSyncNowCountMaxAgeMinutes() {
        return syncNowCountMaxAgeMinutes;
    }

    public void setSyncNowCountMaxAgeMinutes(int syncNowCountMaxAgeMinutes) {
        this.syncNowCountMaxAgeMinutes = syncNowCountMaxAgeMinutes;
    }

    public int getStartMarginDays() {
        return startMarginDays;
    }

    public void setStartMarginDays(int startMarginDays) {
        this.startMarginDays = startMarginDays;
    }

    public long getStartMarginMin() {
        return startMarginMin;
    }

    public void setStartMarginMin(long startMarginMin) {
        this.startMarginMin = startMarginMin;
    }

    public int getSearchProbeLimit() {
        return searchProbeLimit;
    }

    public void setSearchProbeLimit(int searchProbeLimit) {
        this.searchProbeLimit = searchProbeLimit;
    }

    public int getParallelDays() {
        return parallelDays;
    }

    public void setParallelDays(int parallelDays) {
        this.parallelDays = parallelDays;
    }

    public int getRateLimitedRetries() {
        return rateLimitedRetries;
    }

    public void setRateLimitedRetries(int rateLimitedRetries) {
        this.rateLimitedRetries = rateLimitedRetries;
    }

    public int getExitRequiredDays() {
        return Math.max(1, exitRequiredDays);
    }

    public void setExitRequiredDays(int exitRequiredDays) {
        this.exitRequiredDays = exitRequiredDays;
    }

    /**
     * TAXIFY_SIEG_NSU_FIRST_LOADS_PER_INSTANCE (N2-RN-25): firms in the first load (or behind) run by one instance per
     * tick, after every firm up to date; the others wait their turn ({@code FIRST_LOAD_WAITING}).
     */
    private int firstLoadsPerInstance = 1;
    /**
     * TAXIFY_SIEG_NSU_TICK_HARD_DEADLINE_SECONDS (N2-RN-26): from the start of the tick, no cycle goes past this (below
     * the 300 s of the cron), whatever its own budget.
     */
    private int tickHardDeadlineSeconds = 270;
    /**
     * TAXIFY_SIEG_NSU_SENTINEL_COUNT_ENABLED (N2-RN-11, P-N2-07): for a firm out of the parallel, the period mode still
     * counts ({@code contar-xmls} only, never a download) each company's sides of the current month (and, up to day 10,
     * the previous one), at most once every 24 h each.
     */
    private boolean sentinelCountEnabled = false;

    public boolean isSentinelCountEnabled() {
        return sentinelCountEnabled;
    }

    public void setSentinelCountEnabled(boolean sentinelCountEnabled) {
        this.sentinelCountEnabled = sentinelCountEnabled;
    }

    public int getFirstLoadsPerInstance() {
        return firstLoadsPerInstance;
    }

    public void setFirstLoadsPerInstance(int firstLoadsPerInstance) {
        this.firstLoadsPerInstance = firstLoadsPerInstance;
    }

    public int getTickHardDeadlineSeconds() {
        return tickHardDeadlineSeconds;
    }

    public void setTickHardDeadlineSeconds(int tickHardDeadlineSeconds) {
        this.tickHardDeadlineSeconds = tickHardDeadlineSeconds;
    }

    public int getLockWaitCyclesToFail() {
        return lockWaitCyclesToFail;
    }

    public void setLockWaitCyclesToFail(int lockWaitCyclesToFail) {
        this.lockWaitCyclesToFail = lockWaitCyclesToFail;
    }

    /** TAXIFY_SIEG_NSU_READ_FAILURE_AUTO_REPROCESS (N2-RN-32): failures of an older reader are tried again by the cycle. */
    private boolean readFailureAutoReprocess = true;
    /** TAXIFY_SIEG_NSU_READ_FAILURE_REPROCESS_PER_TICK (N2-RN-32): read failures (lots) tried again per cycle. */
    private int readFailureReprocessPerTick = 5;
    /**
     * TAXIFY_SIEG_NSU_UNSUPPORTED_ROOTS (N2-RN-34): root elements, besides the ones listed in the code, counted as
     * {@code unsupported_other} instead of a read failure. Empty by default.
     */
    private List<String> unsupportedRoots = new ArrayList<>();

    /** TAXIFY_SIEG_NSU_HEALTH_ATTENTION_STALE_MINUTES (N2-RN-37): not up to date for longer than this = ATTENTION. */
    private int healthAttentionStaleMinutes = 30;
    /** TAXIFY_SIEG_NSU_HEALTH_CRITICAL_STALE_MINUTES (N2-RN-37): not up to date for longer than this = CRITICAL. */
    private int healthCriticalStaleMinutes = 120;
    /** TAXIFY_SIEG_NSU_HEALTH_CRITICAL_FAILURES (N2-RN-37): failures in a row = CRITICAL (6 ticks = 30 min). */
    private int healthCriticalFailures = 6;

    public int getHealthAttentionStaleMinutes() {
        return healthAttentionStaleMinutes;
    }

    public void setHealthAttentionStaleMinutes(int healthAttentionStaleMinutes) {
        this.healthAttentionStaleMinutes = healthAttentionStaleMinutes;
    }

    public int getHealthCriticalStaleMinutes() {
        return healthCriticalStaleMinutes;
    }

    public void setHealthCriticalStaleMinutes(int healthCriticalStaleMinutes) {
        this.healthCriticalStaleMinutes = healthCriticalStaleMinutes;
    }

    public int getHealthCriticalFailures() {
        return healthCriticalFailures;
    }

    public void setHealthCriticalFailures(int healthCriticalFailures) {
        this.healthCriticalFailures = healthCriticalFailures;
    }

    /**
     * TAXIFY_SIEG_NSU_ALERTS_EMAIL_ENABLED (N2-RN-41): the alert e-mails of the NSU health (CRITICAL right away, a daily
     * digest when something is wrong). On by default, but nothing is sent while {@link #alertsPlatformEmails} is empty.
     */
    private boolean alertsEmailEnabled = true;
    /** TAXIFY_PLATFORM_ALERT_EMAILS: who receives them (the platform's own addresses; empty = nobody). */
    private List<String> alertsPlatformEmails = new ArrayList<>();

    public boolean isAlertsEmailEnabled() {
        return alertsEmailEnabled;
    }

    public void setAlertsEmailEnabled(boolean alertsEmailEnabled) {
        this.alertsEmailEnabled = alertsEmailEnabled;
    }

    public List<String> getAlertsPlatformEmails() {
        return alertsPlatformEmails;
    }

    public void setAlertsPlatformEmails(List<String> alertsPlatformEmails) {
        this.alertsPlatformEmails = alertsPlatformEmails == null ? new ArrayList<>() : alertsPlatformEmails;
    }

    /** The addresses to alert, blanks dropped. */
    public List<String> alertRecipients() {
        return alertsPlatformEmails.stream().map(String::strip).filter(address -> !address.isEmpty()).toList();
    }

    public boolean isReadFailureAutoReprocess() {
        return readFailureAutoReprocess;
    }

    public void setReadFailureAutoReprocess(boolean readFailureAutoReprocess) {
        this.readFailureAutoReprocess = readFailureAutoReprocess;
    }

    public int getReadFailureReprocessPerTick() {
        return Math.max(0, readFailureReprocessPerTick);
    }

    public void setReadFailureReprocessPerTick(int readFailureReprocessPerTick) {
        this.readFailureReprocessPerTick = readFailureReprocessPerTick;
    }

    public List<String> getUnsupportedRoots() {
        return unsupportedRoots;
    }

    public void setUnsupportedRoots(List<String> unsupportedRoots) {
        this.unsupportedRoots = unsupportedRoots == null ? new ArrayList<>() : unsupportedRoots;
    }
}
