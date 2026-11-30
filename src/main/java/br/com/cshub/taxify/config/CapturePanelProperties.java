package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Painel da captura de XML (spec 2026-11-27, seção 10), {@code taxify.capture-panel.*} no application.yaml. As janelas
 * de "em dia" e o limite de "fila parada" são decisões de produto (P-CP-03), não regra fiscal.
 */
@Component
@ConfigurationProperties(prefix = "taxify.capture-panel")
public class CapturePanelProperties {

    /** TAXIFY_CAPTURE_PANEL_SIEG_FRESH_HOURS - janela de "em dia" do canal SIEG (CP-RN-06). */
    private int siegFreshHours = 24;
    /** TAXIFY_CAPTURE_PANEL_DIRECT_FRESH_HOURS - janela de "em dia" da SEFAZ e do ADN (CP-RN-07). */
    private int directFreshHours = 3;
    /**
     * TAXIFY_CAPTURE_PANEL_TRANSIENT_MAX_FAILURES - a transient SIEG failure (429, 5xx) is a warning (ATRASADA) while the
     * stage has fewer failures in a row than this; from it on, COM_ERRO.
     */
    private int transientMaxFailures = 3;
    /** TAXIFY_CAPTURE_PANEL_TRANSIENT_MAX_HOURS - ... and while its last success is at most this many hours old. */
    private int transientMaxHours = 24;
    /** TAXIFY_CAPTURE_PANEL_STALLED_MINUTES - fila SIEG "parada" (CP-RN-12). */
    private int stalledMinutes = 30;
    /** TAXIFY_CAPTURE_PANEL_MAX_PAGE_SIZE - tamanho máximo da página (CP-RN-14). */
    private int maxPageSize = 100;
    /**
     * TAXIFY_CAPTURE_PANEL_PLATFORM_ENABLED - liga a visão da plataforma (CP-RN-02). Desligada, as rotas
     * /platform/capture-panel/** respondem 404. Na EC2, só depois da política de privacidade e do acordo de operador
     * citarem a exceção à F1-RN-15, e com aprovação do Tony.
     */
    private boolean platformEnabled = false;

    /**
     * TAXIFY_CAPTURE_PANEL_COMPLETENESS_ENABLED - completude do painel (spec 2026-11-30): o "no Taxify" passa a contar as
     * notas de qualquer origem, a situação usa esse número e a matriz de completude aparece. Nasce desligada (Tony aprova).
     */
    private boolean completenessEnabled = false;
    /**
     * TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNT_MATCH_MINUTES - CMP-RN-06: the NFC-e, CT-e and NFS-e totals only compare when
     * counted at most this many minutes apart from the NF-e total of the same side.
     */
    private int completenessCountMatchMinutes = 10;

    public boolean isCompletenessEnabled() {
        return completenessEnabled;
    }

    public void setCompletenessEnabled(boolean completenessEnabled) {
        this.completenessEnabled = completenessEnabled;
    }

    public int getCompletenessCountMatchMinutes() {
        return completenessCountMatchMinutes;
    }

    public void setCompletenessCountMatchMinutes(int completenessCountMatchMinutes) {
        this.completenessCountMatchMinutes = completenessCountMatchMinutes;
    }

    /**
     * TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNTERS_ENABLED - keeps {@code fiscal_document_day_counts} and lets the panel read it
     * (CMP-RN-12); off, the panel counts the notes live (exact, slower). Ligar com a completude, depois de medir.
     */
    private boolean completenessCountersEnabled = false;
    /** TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNTERS_MARGIN_MINUTES - transactions still committing around a build. */
    private int completenessCountersMarginMinutes = 30;
    /**
     * TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNTERS_TX_TIMEOUT_SECONDS - with the counters on, no transaction of the application lasts
     * longer than this; it must be smaller than the margin (see {@link TransactionTimeoutGuard}).
     */
    private int completenessCountersTxTimeoutSeconds = 1200;
    /** TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNTERS_MAX_AGE_MINUTES - a table built longer ago than this is not read. */
    private int completenessCountersMaxAgeMinutes = 15;

    public boolean isCompletenessCountersEnabled() {
        return completenessCountersEnabled;
    }

    public void setCompletenessCountersEnabled(boolean completenessCountersEnabled) {
        this.completenessCountersEnabled = completenessCountersEnabled;
    }

    public int getCompletenessCountersMarginMinutes() {
        return completenessCountersMarginMinutes;
    }

    public void setCompletenessCountersMarginMinutes(int minutes) {
        this.completenessCountersMarginMinutes = minutes;
    }

    public int getCompletenessCountersTxTimeoutSeconds() {
        return completenessCountersTxTimeoutSeconds;
    }

    public void setCompletenessCountersTxTimeoutSeconds(int seconds) {
        this.completenessCountersTxTimeoutSeconds = seconds;
    }

    public int getCompletenessCountersMaxAgeMinutes() {
        return completenessCountersMaxAgeMinutes;
    }

    public void setCompletenessCountersMaxAgeMinutes(int minutes) {
        this.completenessCountersMaxAgeMinutes = minutes;
    }

    public int getSiegFreshHours() {
        return siegFreshHours;
    }

    public void setSiegFreshHours(int siegFreshHours) {
        this.siegFreshHours = siegFreshHours;
    }

    public int getDirectFreshHours() {
        return directFreshHours;
    }

    public void setDirectFreshHours(int directFreshHours) {
        this.directFreshHours = directFreshHours;
    }

    public int getTransientMaxFailures() {
        return transientMaxFailures;
    }

    public void setTransientMaxFailures(int transientMaxFailures) {
        this.transientMaxFailures = transientMaxFailures;
    }

    public int getTransientMaxHours() {
        return transientMaxHours;
    }

    public void setTransientMaxHours(int transientMaxHours) {
        this.transientMaxHours = transientMaxHours;
    }

    public int getStalledMinutes() {
        return stalledMinutes;
    }

    public void setStalledMinutes(int stalledMinutes) {
        this.stalledMinutes = stalledMinutes;
    }

    public int getMaxPageSize() {
        return maxPageSize;
    }

    public void setMaxPageSize(int maxPageSize) {
        this.maxPageSize = maxPageSize;
    }

    public boolean isPlatformEnabled() {
        return platformEnabled;
    }

    public void setPlatformEnabled(boolean platformEnabled) {
        this.platformEnabled = platformEnabled;
    }
}
