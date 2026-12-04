package br.com.cshub.taxify.dto.capture;

import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * {@code GET /capture-panel} e {@code GET /platform/capture-panel} (seção 8 da spec 2026-11-27): o resumo do escopo, a
 * saúde da fila SIEG e a página de empresas. Datas e horas em America/Recife, ISO 8601 com o fuso.
 */
public record CapturePanelResponseDTO(Summary summary, Queue queue, Page page, boolean syncNowAllSources) {

    /** {@code syncNowAllSources} (spec 2026-12-03): the value of TAXIFY_SYNC_NOW_ALL_SOURCES_ENABLED, for the button. */
    public CapturePanelResponseDTO(Summary summary, Queue queue, Page page) {
        this(summary, queue, page, false);
    }

    public CapturePanelResponseDTO withSyncNowAllSources(boolean enabled) {
        return new CapturePanelResponseDTO(summary, queue, page, enabled);
    }

    /**
     * Contagem por situação geral (sem os filtros de situação), as empresas sem certificado A1 (CNC-RN-07) e a última
     * empresa atendida do escopo (CP-RN-12). {@code completeness} (spec 2026-11-30): COMPLETE, MISSING, NOT_GUARANTEED and
     * NO_REFERENCE on the same base as {@code byStatus}; null with the completeness off.
     */
    /**
     * {@code statePortalStale} (spec 2026-12-04, 6.4): companies with the state portal channel STALE; absent when off.
     * {@code statePortalCollector} (PES-RN-28): the last import, the 24 h banner and the catch-up; absent when the
     * collector is off for the firm.
     */
    public record Summary(Map<String, Long> byStatus, MissingCertificate missingCertificate, OffsetDateTime lastAttemptAt,
                          Map<String, Long> completeness,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Long statePortalStale,
                          @JsonInclude(JsonInclude.Include.NON_NULL) StatePortalDTOs.CollectorStatus statePortalCollector) {

        public Summary(Map<String, Long> byStatus, MissingCertificate missingCertificate, OffsetDateTime lastAttemptAt,
                       Map<String, Long> completeness) {
            this(byStatus, missingCertificate, lastAttemptAt, completeness, null, null);
        }
    }

    /**
     * Sem certificado A1 da empresa nem da matriz (spec 2026-11-28, CNC-RN-07), na mesma base do {@code byStatus}.
     *
     * @param companies empresas com SEFAZ ou ADN {@code NOT_CONFIGURED}
     * @param sefaz     empresas com o SEFAZ {@code NOT_CONFIGURED}
     * @param adn       empresas com o ADN {@code NOT_CONFIGURED}
     */
    /** {@code sefazCte}: the CT-e channel of the SEFAZ (CTD-RN-21, additive); {@code companies} still counts each once. */
    public record MissingCertificate(long companies, long sefaz, long adn, long sefazCte) {
    }

    /**
     * @param health                RUNNING, STALLED ou DISABLED (FISCAL_XML_SYNC_ENABLED=false)
     * @param stalledSince          a última tentativa da plataforma, quando parada (só na visão da plataforma)
     * @param observedLapMinutes    agora − a tentativa mais antiga entre as empresas com direito (a idade da primeira da
     *                              fila); null se nenhuma foi tentada; null na visão do escritório
     * @param neverAttempted        empresas com direito nunca tentadas, no escopo da consulta (> 0 = "volta incompleta")
     * @param theoreticalLapMinutes ceil(N / vagas regulares) × intervalo do cron - "pelo menos" (null no escritório)
     * @param nextTickAt            próxima rodada do cron
     * @param intervalMinutes       intervalo entre duas rodadas
     * @param batchSize             empresas por rodada
     * @param prioritySlotsInUse    vagas da rodada tomadas por pedidos de "Sincronizar agora"
     * @param openPriorityRequests  pedidos abertos na plataforma (só na visão da plataforma; null no escritório)
     * @param slow                  true when the theoretical lap is above the SIEG meta (ATR-RN-06); null with the key off
     * @param slowMessage           the text of the slow lap, resolved ("cerca de 25 h" on the platform, "mais de 24 h" for the firm);
     *                              null when not slow
     */
    public record Queue(String health, OffsetDateTime stalledSince, Long observedLapMinutes, int neverAttempted,
                        Long theoreticalLapMinutes, OffsetDateTime nextTickAt, Long intervalMinutes, int batchSize,
                        int prioritySlotsInUse, Integer openPriorityRequests, Boolean slow, String slowMessage) {
    }

    public record Page(List<CaptureCompanyDTO> content, long totalElements, int totalPages, int number, int size) {
    }
}
