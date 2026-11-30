package br.com.cshub.taxify.integration.sieg;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "sieg")
public class SiegProperties {

    private String baseUrl = "https://api.sieg.com";
    private String clientId;
    private String clientSecret;
    private String tokenUrl;
    private int maxRequestsPerMinute = 2;
    /**
     * TAXIFY_SIEG_RATE_LIMIT_MARGIN_SECONDS - seconds added to the limiter's 60 s window: SIEG counts the minute by its own
     * clock (arrival of the request), not by when this instance let the call out, so two windows back to back at the
     * edge read as 3 calls in a minute there (HTTP 429). 0 = the bare 60 s.
     */
    private int rateLimitMarginSeconds = 5;
    private final TransientRetry transientRetry = new TransientRetry();
    /**
     * TAXIFY_SIEG_EVENTS_ONLY_RECENT_NOTES - the daily event sweep of a side only asks SIEG when the database has a note
     * of that side issued in the sweep's window (a local query); false = every side, every day (the old behavior).
     */
    private boolean eventsOnlyWithRecentNotes = true;
    private final RequestLog requestLog = new RequestLog();

    /** The once-a-day log line of this instance's SIEG requests by purpose (SiegRequestMeter). */
    public static class RequestLog {
        /** TAXIFY_SIEG_REQUEST_LOG_ENABLED */
        private boolean enabled = true;
        /** TAXIFY_SIEG_REQUEST_LOG_CRON (America/Recife) */
        private String cron = "0 59 23 * * *";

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
    }

    /**
     * A 429 or a 502/503/504 of SIEG is retried in the same call (the company does not wait for its next turn of the
     * queue): {@code Retry-After} when SIEG sends it, else {@code baseDelaySeconds} doubling, never over
     * {@code maxDelaySeconds}. Every retry goes through the limiter again, and the wait holds every SIEG call of the
     * instance (not only this one), so a retry never makes a burst.
     */
    public static class TransientRetry {
        /** TAXIFY_SIEG_TRANSIENT_RETRIES - retries of one call (0 = none, the old behavior). */
        private int maxRetries = 2;
        /** TAXIFY_SIEG_TRANSIENT_RETRY_BASE_SECONDS */
        private int baseDelaySeconds = 30;
        /** TAXIFY_SIEG_TRANSIENT_RETRY_MAX_SECONDS - also the cap of a Retry-After. */
        private int maxDelaySeconds = 120;

        public int getMaxRetries() {
            return maxRetries;
        }

        public void setMaxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
        }

        public int getBaseDelaySeconds() {
            return baseDelaySeconds;
        }

        public void setBaseDelaySeconds(int baseDelaySeconds) {
            this.baseDelaySeconds = baseDelaySeconds;
        }

        public int getMaxDelaySeconds() {
            return maxDelaySeconds;
        }

        public void setMaxDelaySeconds(int maxDelaySeconds) {
            this.maxDelaySeconds = maxDelaySeconds;
        }
    }

    public TransientRetry getTransientRetry() {
        return transientRetry;
    }

    public int getRateLimitMarginSeconds() {
        return rateLimitMarginSeconds;
    }

    public void setRateLimitMarginSeconds(int rateLimitMarginSeconds) {
        this.rateLimitMarginSeconds = rateLimitMarginSeconds;
    }

    public boolean isEventsOnlyWithRecentNotes() {
        return eventsOnlyWithRecentNotes;
    }

    public void setEventsOnlyWithRecentNotes(boolean eventsOnlyWithRecentNotes) {
        this.eventsOnlyWithRecentNotes = eventsOnlyWithRecentNotes;
    }

    public RequestLog getRequestLog() {
        return requestLog;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getClientSecret() {
        return clientSecret;
    }

    public void setClientSecret(String clientSecret) {
        this.clientSecret = clientSecret;
    }

    public String getTokenUrl() {
        return tokenUrl;
    }

    public void setTokenUrl(String tokenUrl) {
        this.tokenUrl = tokenUrl;
    }

    public int getMaxRequestsPerMinute() {
        return maxRequestsPerMinute;
    }

    public void setMaxRequestsPerMinute(int maxRequestsPerMinute) {
        this.maxRequestsPerMinute = maxRequestsPerMinute;
    }
}
