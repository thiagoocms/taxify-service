package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Captura das saídas nos portais estaduais (spec 2026-12-04-captura-saidas-por-uf, seção 8), {@code taxify.state-portal.*}
 * no application.yaml. Tudo nasce desligado: a importação assistida ({@code TAXIFY_STATE_PORTAL_IMPORT_ENABLED}), a coleta
 * no navegador do Fiscal ({@code TAXIFY_STATE_PORTAL_COLLECTOR_ENABLED}) e a leitura da lista de vinculadas
 * ({@code TAXIFY_STATE_PORTAL_LINKED_ENABLED}). Sem UF ({@code TAXIFY_STATE_PORTAL_UFS} vazio) nenhuma empresa é atendida.
 */
@Component
@ConfigurationProperties(prefix = "taxify.state-portal")
public class StatePortalProperties {

    /** TAXIFY_STATE_PORTAL_IMPORT_ENABLED (PES-RN-03): o teto. Desligado = rotas com 404 e sem canal no painel. */
    private boolean importEnabled = false;
    /** TAXIFY_STATE_PORTAL_UFS (PES-RN-03): as UFs ligadas; vazio = nenhuma. */
    private List<String> ufs = new ArrayList<>();
    /** TAXIFY_STATE_PORTAL_FIRMS (PES-RN-03, 16): os escritórios liberados com o catálogo de funcionalidades desligado. */
    private List<String> firms = new ArrayList<>();
    /** TAXIFY_STATE_PORTAL_IMPORT_MAX_FILES (PES-RN-06). */
    private int importMaxFiles = 50;
    /** TAXIFY_STATE_PORTAL_IMPORT_MAX_MB (PES-RN-06): o total do envio; alinhado ao multipart do Spring e do Caddy. */
    private int importMaxMb = 50;
    /** TAXIFY_STATE_PORTAL_REMINDER_DAYS (PES-RN-14). */
    private int reminderDays = 7;
    /**
     * TAXIFY_STATE_PORTAL_COVERAGE_CACHE_SECONDS (incident of 04/12): the outgoing notes of a firm are read at most once
     * in this interval by the coverage, the panel and the plan; 0 = every request reads.
     */
    private int coverageCacheSeconds = 60;

    private final Collector collector = new Collector();
    private final Linked linked = new Linked();

    /** Fase 1b (seção 5.5). */
    public static class Collector {
        /** TAXIFY_STATE_PORTAL_COLLECTOR_ENABLED (PES-RN-16). */
        private boolean enabled = false;
        private int pauseMinMs = 2500;
        private int pauseMaxMs = 3000;
        /**
         * Optional ceiling per session/round; 0 (the default, Tony 2026-12-03) = none: the extension goes on until the
         * e-Fisco session ends. The daily quota below is the safety lock.
         */
        private int maxRequestsPerSession = 0;
        /** TAXIFY_STATE_PORTAL_COLLECTOR_MAX_REQUESTS_PER_DAY: the atomic daily quota per firm (Recife), in any mode. */
        private int maxRequestsPerDay = 3000;
        /**
         * TAXIFY_STATE_PORTAL_COLLECTOR_FIRM_DAILY_LIMITS: per-firm override of the daily quota,
         * {@code "<firmId>:<limit>,<firmId>:<limit>"}; an invalid entry is ignored.
         */
        private List<String> firmDailyLimits = new ArrayList<>();
        private int catchupEveryMinutes = 10;
        private int quotaBlock = 25;
        private int initialLoadDays = 56;
        private int rereadDays = 2;
        private String mainRunAt = "08:00";
        private int intradayEveryMinutes = 120;
        /**
         * The window of the smaller rounds: 24 h by default (Tony, 2026-12-03 - the import may run at any hour; the
         * ceilings do not change). Only an optional setting, never enforced by the backend's quota or plan.
         */
        private String intradayFrom = "00:00";
        private String intradayTo = "23:59";
        /** TAXIFY_STATE_PORTAL_COLLECTOR_INTRADAY_WINDOW_ENABLED: the extension only applies the window when true. */
        private boolean intradayWindowEnabled = false;
        /** TAXIFY_STATE_PORTAL_COLLECTOR_TOKEN_TTL_HOURS (PES-RN-23): validity of the collector token (1..24). */
        private int tokenTtlHours = 12;
        private int staleHours = 24;
        /**
         * TAXIFY_STATE_PORTAL_COLLECTOR_REQUIRE_LINKED_LIST (PES-RN-21): only the companies of the linked list enter the
         * plan, and without a read list the plan answers 409. {@code false} only for the CS Hub test while the list's
         * navigation is not mapped (LEV-PE-3): then every PE company of the firm (scope rules kept) enters the plan.
         */
        private boolean requireLinkedList = true;

        /** The extension never goes below this, whatever the plan says (PES-RN-19). */
        public static final int MIN_PAUSE_MS = 2500;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getPauseMinMs() {
            return Math.max(MIN_PAUSE_MS, pauseMinMs);
        }

        public void setPauseMinMs(int pauseMinMs) {
            this.pauseMinMs = pauseMinMs;
        }

        public int getPauseMaxMs() {
            return Math.max(getPauseMinMs(), pauseMaxMs);
        }

        public void setPauseMaxMs(int pauseMaxMs) {
            this.pauseMaxMs = pauseMaxMs;
        }

        public int getMaxRequestsPerSession() {
            return Math.max(0, maxRequestsPerSession);
        }

        public void setMaxRequestsPerSession(int maxRequestsPerSession) {
            this.maxRequestsPerSession = maxRequestsPerSession;
        }

        public int getMaxRequestsPerDay() {
            return Math.max(0, maxRequestsPerDay);
        }

        public void setMaxRequestsPerDay(int maxRequestsPerDay) {
            this.maxRequestsPerDay = maxRequestsPerDay;
        }

        public List<String> getFirmDailyLimits() {
            return firmDailyLimits;
        }

        public void setFirmDailyLimits(List<String> firmDailyLimits) {
            this.firmDailyLimits = firmDailyLimits == null ? new ArrayList<>() : new ArrayList<>(firmDailyLimits);
        }

        /** The daily quota of one firm: its override, else {@link #getMaxRequestsPerDay()}. */
        public int dailyLimitOf(UUID firmId) {
            for (String entry : firmDailyLimits) {
                if (entry == null) {
                    continue;
                }
                String[] parts = entry.strip().split(":");
                if (parts.length == 2 && firmId != null && firmId.equals(uuidOrNull(parts[0].strip()))) {
                    try {
                        return Math.max(0, Integer.parseInt(parts[1].strip()));
                    } catch (NumberFormatException ignored) {
                        // an invalid entry is ignored
                    }
                }
            }
            return getMaxRequestsPerDay();
        }

        public int getCatchupEveryMinutes() {
            return Math.max(1, catchupEveryMinutes);
        }

        public void setCatchupEveryMinutes(int catchupEveryMinutes) {
            this.catchupEveryMinutes = catchupEveryMinutes;
        }

        public int getQuotaBlock() {
            return Math.max(1, quotaBlock);
        }

        public void setQuotaBlock(int quotaBlock) {
            this.quotaBlock = quotaBlock;
        }

        public int getInitialLoadDays() {
            return Math.max(1, initialLoadDays);
        }

        public void setInitialLoadDays(int initialLoadDays) {
            this.initialLoadDays = initialLoadDays;
        }

        public int getRereadDays() {
            return Math.max(0, rereadDays);
        }

        public void setRereadDays(int rereadDays) {
            this.rereadDays = rereadDays;
        }

        public String getMainRunAt() {
            return mainRunAt;
        }

        public void setMainRunAt(String mainRunAt) {
            this.mainRunAt = mainRunAt;
        }

        public int getIntradayEveryMinutes() {
            return Math.max(0, intradayEveryMinutes);
        }

        public void setIntradayEveryMinutes(int intradayEveryMinutes) {
            this.intradayEveryMinutes = intradayEveryMinutes;
        }

        public String getIntradayFrom() {
            return intradayFrom;
        }

        public void setIntradayFrom(String intradayFrom) {
            this.intradayFrom = intradayFrom;
        }

        public String getIntradayTo() {
            return intradayTo;
        }

        public void setIntradayTo(String intradayTo) {
            this.intradayTo = intradayTo;
        }

        public boolean isRequireLinkedList() {
            return requireLinkedList;
        }

        public void setRequireLinkedList(boolean requireLinkedList) {
            this.requireLinkedList = requireLinkedList;
        }

        public int getStaleHours() {
            return Math.max(1, staleHours);
        }

        public void setStaleHours(int staleHours) {
            this.staleHours = staleHours;
        }

        public boolean isIntradayWindowEnabled() {
            return intradayWindowEnabled;
        }

        public void setIntradayWindowEnabled(boolean intradayWindowEnabled) {
            this.intradayWindowEnabled = intradayWindowEnabled;
        }

        public int getTokenTtlHours() {
            return Math.max(1, Math.min(24, tokenTtlHours));
        }

        public void setTokenTtlHours(int tokenTtlHours) {
            this.tokenTtlHours = tokenTtlHours;
        }

        /** "08:00" as a time; an invalid value falls back to {@code fallback}. */
        public static String time(String value, String fallback) {
            try {
                return LocalTime.parse(value == null ? "" : value.strip()).toString();
            } catch (RuntimeException e) {
                return fallback;
            }
        }
    }

    /** PES-RN-22: a leitura de "Empresas sob Responsabilidade" no e-Fisco, com o login da Fronteira. */
    public static class Linked {
        /** TAXIFY_STATE_PORTAL_LINKED_ENABLED: a rotina diária e o botão "Atualizar lista". */
        private boolean enabled = false;
        /** TAXIFY_STATE_PORTAL_LINKED_CRON (Recife). */
        private String cron = "0 40 6 * * *";
        /** Mínimo entre duas leituras do mesmo escritório. */
        private int minMinutesBetweenReads = 60;
        /** Reserva do escritório entre instâncias durante a leitura. */
        private int leaseMinutes = 10;
        /** A lista vale para o NOT_LINKED por este tempo depois da última leitura com sucesso (PES-RN-14 1a). */
        private int validHours = 48;
        /**
         * TAXIFY_STATE_PORTAL_LINKED_PATH / _MENU: o serviço e o {@code cd_menu} de "Empresas sob Responsabilidade"
         * ({@code PRConsultarEmpresasPorContador}). Vazios até a LEV-PE-3 mapear a navegação: a leitura grava
         * {@code status=ERROR, code=NOT_MAPPED} sem chamar o e-Fisco.
         */
        private String path = "";
        private String menu = "";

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

        public int getMinMinutesBetweenReads() {
            return Math.max(1, minMinutesBetweenReads);
        }

        public void setMinMinutesBetweenReads(int minMinutesBetweenReads) {
            this.minMinutesBetweenReads = minMinutesBetweenReads;
        }

        public int getLeaseMinutes() {
            return Math.max(1, leaseMinutes);
        }

        public void setLeaseMinutes(int leaseMinutes) {
            this.leaseMinutes = leaseMinutes;
        }

        public int getValidHours() {
            return Math.max(1, validHours);
        }

        public void setValidHours(int validHours) {
            this.validHours = validHours;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public String getMenu() {
            return menu;
        }

        public void setMenu(String menu) {
            this.menu = menu;
        }
    }

    public boolean isImportEnabled() {
        return importEnabled;
    }

    public void setImportEnabled(boolean importEnabled) {
        this.importEnabled = importEnabled;
    }

    public List<String> getUfs() {
        return ufs;
    }

    public void setUfs(List<String> ufs) {
        this.ufs = ufs == null ? new ArrayList<>() : new ArrayList<>(ufs);
    }

    /** The enabled UFs, upper case and without blanks. */
    public Set<String> enabledUfs() {
        return ufs.stream().filter(Objects::nonNull).map(value -> value.strip().toUpperCase(Locale.ROOT))
                .filter(value -> !value.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    public List<String> getFirms() {
        return firms;
    }

    public void setFirms(List<String> firms) {
        this.firms = firms == null ? new ArrayList<>() : new ArrayList<>(firms);
    }

    public Set<UUID> firmIds() {
        return firms.stream().filter(Objects::nonNull).map(String::strip).filter(value -> !value.isEmpty())
                .map(StatePortalProperties::uuidOrNull).filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    }

    public int getImportMaxFiles() {
        return Math.max(1, importMaxFiles);
    }

    public void setImportMaxFiles(int importMaxFiles) {
        this.importMaxFiles = importMaxFiles;
    }

    public int getImportMaxMb() {
        return Math.max(1, importMaxMb);
    }

    public void setImportMaxMb(int importMaxMb) {
        this.importMaxMb = importMaxMb;
    }

    public int getCoverageCacheSeconds() {
        return Math.max(0, coverageCacheSeconds);
    }

    public void setCoverageCacheSeconds(int coverageCacheSeconds) {
        this.coverageCacheSeconds = coverageCacheSeconds;
    }

    public int getReminderDays() {
        return Math.max(0, reminderDays);
    }

    public void setReminderDays(int reminderDays) {
        this.reminderDays = reminderDays;
    }

    public Collector getCollector() {
        return collector;
    }

    public Linked getLinked() {
        return linked;
    }

    private static UUID uuidOrNull(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
