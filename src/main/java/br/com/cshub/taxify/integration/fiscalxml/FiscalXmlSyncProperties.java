package br.com.cshub.taxify.integration.fiscalxml;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import br.com.cshub.taxify.enumerated.ServiceInvoiceCountGate;

import java.time.LocalDate;

/**
 * Provider-agnostic settings for {@link br.com.cshub.taxify.service.FiscalXmlSyncScheduler}.
 * {@code provider} picks which {@link FiscalXmlProvider} bean (by name) the scheduler calls;
 * everything provider-specific (credentials, rate limits, storage path...) stays in that
 * provider's own properties (e.g. {@code SiegProperties}).
 *
 * <p>{@code batchSize} exists because the provider's own rate limit (e.g. SIEG's 2
 * requests/minute, account-wide - not per company) makes it impossible to sync every
 * company in one run once there are more companies than the limit allows per tick:
 * doing so would block the scheduler thread for minutes syncing everyone serially,
 * risking runs piling up past {@code cron}'s own interval. Instead, each tick only
 * syncs {@code batchSize} companies (round-robin, so every company eventually gets a
 * turn), and {@code cron} is meant to fire much more often than the old "everyone,
 * hourly" default - tune {@code batchSize} to whatever the active provider can take
 * per tick (e.g. batch-size 2 with a once-a-minute cron matches SIEG's 2 req/min).
 */
@Component
@ConfigurationProperties(prefix = "fiscal-xml.sync")
public class FiscalXmlSyncProperties {

    private boolean enabled = true;
    private String cron = "0 * * * * *";
    private String provider = "sieg";
    private int batchSize = 2;
    private LocalDate referenceDate;
    private String storagePath = "./data/fiscal-xml";
    /**
     * TAXIFY_SIEG_ZERO_TOTAL_RECOUNT_HOURS - a side checked today whose provider total is 0 counts as up to date for this
     * many hours, then it is counted again (A3; 6 h, decision of 2026-11-27). 0 = counted on every attempt (the old
     * behavior).
     */
    private int zeroTotalRecountHours = 6;
    /**
     * TAXIFY_SIEG_PREVIOUS_MONTH_DAYS - up to this day of the month the previous month's NF-e are checked too, once a day
     * per side, by the provider's count (decision of 2026-11-27, default 10). 0 = never.
     */
    private int previousMonthDays = 10;
    /** TAXIFY_SIEG_NFSE_COUNT_GATE - off, shadow (default) or on: see {@link ServiceInvoiceCountGate}. */
    private ServiceInvoiceCountGate serviceInvoiceCountGate = ServiceInvoiceCountGate.SHADOW;
    /**
     * TAXIFY_SIEG_PERIOD_CTE_ENABLED - the period mode also brings the company's CT-e (stage SIEG_CTE, as issuer and as
     * recipient), for the firms not replaced by the NSU. Off by default (rollout).
     */
    private boolean periodCteEnabled;
    /**
     * TAXIFY_SIEG_PERIOD_NFCE_ENABLED - the period mode also brings the company's NFC-e (stage SIEG_NFCE, as issuer and as
     * recipient), for the firms not replaced by the NSU. Off by default (rollout).
     */
    private boolean periodNfceEnabled;

    public boolean isPeriodCteEnabled() {
        return periodCteEnabled;
    }

    public void setPeriodCteEnabled(boolean periodCteEnabled) {
        this.periodCteEnabled = periodCteEnabled;
    }

    public boolean isPeriodNfceEnabled() {
        return periodNfceEnabled;
    }

    public void setPeriodNfceEnabled(boolean periodNfceEnabled) {
        this.periodNfceEnabled = periodNfceEnabled;
    }

    /** Whether the period mode brings {@code type} too. */
    public boolean isPeriodEnabled(PeriodDocumentType type) {
        return type == PeriodDocumentType.CTE ? periodCteEnabled : periodNfceEnabled;
    }

    public int getPreviousMonthDays() {
        return previousMonthDays;
    }

    public void setPreviousMonthDays(int previousMonthDays) {
        this.previousMonthDays = previousMonthDays;
    }

    public int getZeroTotalRecountHours() {
        return zeroTotalRecountHours;
    }

    public void setZeroTotalRecountHours(int zeroTotalRecountHours) {
        this.zeroTotalRecountHours = zeroTotalRecountHours;
    }

    public ServiceInvoiceCountGate getServiceInvoiceCountGate() {
        return serviceInvoiceCountGate;
    }

    public void setServiceInvoiceCountGate(ServiceInvoiceCountGate serviceInvoiceCountGate) {
        this.serviceInvoiceCountGate = serviceInvoiceCountGate;
    }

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

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public LocalDate getReferenceDate() {
        return referenceDate;
    }

    public void setReferenceDate(LocalDate referenceDate) {
        this.referenceDate = referenceDate;
    }

    public String getStoragePath() {
        return storagePath;
    }

    public void setStoragePath(String xmlStoragePath) {
        this.storagePath = xmlStoragePath;
    }
}
