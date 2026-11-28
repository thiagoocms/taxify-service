package br.com.cshub.taxify.service.capture.period;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * The period-mode queue and its limits (NSU-RN-28, 29). {@code queueManualRequests} (off by default) turns the
 * "Sincronizar" of the notes and of the NFS-e into queued tasks with the new 202 answer; off, both keep the synchronous
 * answer of today, so the current front keeps working until it moves to the new contract (F-NSU-03).
 * {@code credentialLimiter} (off by default) moves the period mode's 2 req/min from the in-memory limiter of each
 * instance to the database, per API key and endpoint.
 */
@Component
@ConfigurationProperties(prefix = "taxify.capture-period")
public class PeriodQueueProperties {

    /** TAXIFY_CAPTURE_PERIOD_QUEUE_ENABLED */
    private boolean queueManualRequests = false;
    /** TAXIFY_CAPTURE_PERIOD_MAX_OPEN_PER_FIRM */
    private int maxOpenPerFirm = 24;
    /** TAXIFY_CAPTURE_PERIOD_MAX_MONTHS_PER_REQUEST */
    private int maxMonthsPerRequest = 12;
    /** TAXIFY_SIEG_PERIOD_CREDENTIAL_LIMITER_ENABLED */
    private boolean credentialLimiter = false;
    /** TAXIFY_SIEG_PERIOD_DOWNLOAD_PER_MINUTE (per API key) */
    private int downloadPerMinute = 2;
    /** TAXIFY_SIEG_PERIOD_COUNT_PER_MINUTE (per API key) */
    private int countPerMinute = 5;

    public boolean isQueueManualRequests() {
        return queueManualRequests;
    }

    public void setQueueManualRequests(boolean queueManualRequests) {
        this.queueManualRequests = queueManualRequests;
    }

    public int getMaxOpenPerFirm() {
        return Math.max(1, maxOpenPerFirm);
    }

    public void setMaxOpenPerFirm(int maxOpenPerFirm) {
        this.maxOpenPerFirm = maxOpenPerFirm;
    }

    public int getMaxMonthsPerRequest() {
        return Math.max(1, maxMonthsPerRequest);
    }

    public void setMaxMonthsPerRequest(int maxMonthsPerRequest) {
        this.maxMonthsPerRequest = maxMonthsPerRequest;
    }

    public boolean isCredentialLimiter() {
        return credentialLimiter;
    }

    public void setCredentialLimiter(boolean credentialLimiter) {
        this.credentialLimiter = credentialLimiter;
    }

    public int getDownloadPerMinute() {
        return downloadPerMinute;
    }

    public void setDownloadPerMinute(int downloadPerMinute) {
        this.downloadPerMinute = downloadPerMinute;
    }

    public int getCountPerMinute() {
        return countPerMinute;
    }

    public void setCountPerMinute(int countPerMinute) {
        this.countPerMinute = countPerMinute;
    }
}
