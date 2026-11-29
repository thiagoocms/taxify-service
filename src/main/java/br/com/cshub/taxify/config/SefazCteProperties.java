package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * CT-e pela SEFAZ (spec 2026-11-29-cte-pela-sefaz, seção 8), {@code taxify.sefaz-cte.*} no application.yaml. Ligado por
 * padrão (decisão do Tony, CTD-RN-02) e desligável sem deploy; independente de {@code sefaz.dist.enabled} (a NF-e).
 */
@Component
@ConfigurationProperties(prefix = "taxify.sefaz-cte")
public class SefazCteProperties {

    /** NT 2015.002 v1.05, 2.5: "aguardar um tempo mínimo de uma hora" - a espera nunca fica abaixo disso. */
    public static final int MIN_WAIT_MINUTES = 60;

    /** TAXIFY_SEFAZ_CTE_ENABLED (CTD-RN-02). */
    private boolean enabled = true;
    /** TAXIFY_SEFAZ_CTE_CRON (CTD-RN-16), horário de Recife. */
    private String cron = "0 45 * * * *";
    /** TAXIFY_SEFAZ_CTE_PRODUCTION: false = homologação (tpAmb 2). */
    private boolean production = true;
    /** Portal CT-e, Relação de Serviços Web (Ambiente Nacional, CTeDistribuicaoDFe 1.00). */
    private String url = "https://www1.cte.fazenda.gov.br/CTeDistribuicaoDFe/CTeDistribuicaoDFe.asmx";
    /** Portal de Homologação do CT-e, Relação de Serviços Web. */
    private String homologationUrl = "https://hom1.cte.fazenda.gov.br/CTeDistribuicaoDFe/CTeDistribuicaoDFe.asmx";
    /** TAXIFY_SEFAZ_CTE_MAX_BATCHES: lotes de até 50 documentos por empresa por rodada (CTD-RN-05). */
    private int maxBatches = 20;
    /** TAXIFY_SEFAZ_CTE_MANUAL_MAX_BATCHES: lotes do "Capturar agora" (CTD-RN-18). */
    private int manualMaxBatches = 5;
    /** TAXIFY_SEFAZ_CTE_PAUSE_MILLIS: pausa entre lotes (CTD-RN-05). */
    private long pauseMillis = 2000;
    /** TAXIFY_SEFAZ_CTE_WAIT_MINUTES: espera depois de "em dia" ou de 656 (CTD-RN-07, 08); nunca abaixo de 60. */
    private int waitMinutes = 65;
    /** TAXIFY_SEFAZ_CTE_TICK_BUDGET_MINUTES: orçamento de uma rodada do agendador (CTD-RN-16). */
    private int tickBudgetMinutes = 50;
    /** TAXIFY_SEFAZ_CTE_LEASE_MINUTES: reserva de uma empresa (CTD-RN-17). */
    private int leaseMinutes = 30;
    /** TAXIFY_SEFAZ_CTE_TIMEOUT_SECONDS: tempo máximo de uma chamada (CTD-RN-03). */
    private int timeoutSeconds = 90;

    public String endpoint() {
        return production ? url : homologationUrl;
    }

    public String tpAmb() {
        return production ? "1" : "2";
    }

    /** CTD-RN-07: o valor configurado, nunca abaixo de {@link #MIN_WAIT_MINUTES}. */
    public int effectiveWaitMinutes() {
        return Math.max(MIN_WAIT_MINUTES, waitMinutes);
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

    public boolean isProduction() {
        return production;
    }

    public void setProduction(boolean production) {
        this.production = production;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getHomologationUrl() {
        return homologationUrl;
    }

    public void setHomologationUrl(String homologationUrl) {
        this.homologationUrl = homologationUrl;
    }

    public int getMaxBatches() {
        return maxBatches;
    }

    public void setMaxBatches(int maxBatches) {
        this.maxBatches = maxBatches;
    }

    public int getManualMaxBatches() {
        return manualMaxBatches;
    }

    public void setManualMaxBatches(int manualMaxBatches) {
        this.manualMaxBatches = manualMaxBatches;
    }

    public long getPauseMillis() {
        return pauseMillis;
    }

    public void setPauseMillis(long pauseMillis) {
        this.pauseMillis = pauseMillis;
    }

    public int getWaitMinutes() {
        return waitMinutes;
    }

    public void setWaitMinutes(int waitMinutes) {
        this.waitMinutes = waitMinutes;
    }

    public int getTickBudgetMinutes() {
        return tickBudgetMinutes;
    }

    public void setTickBudgetMinutes(int tickBudgetMinutes) {
        this.tickBudgetMinutes = tickBudgetMinutes;
    }

    public int getLeaseMinutes() {
        return leaseMinutes;
    }

    public void setLeaseMinutes(int leaseMinutes) {
        this.leaseMinutes = leaseMinutes;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }
}
