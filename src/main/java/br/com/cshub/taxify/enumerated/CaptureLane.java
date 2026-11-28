package br.com.cshub.taxify.enumerated;

/**
 * One endpoint of a provider with its own per-minute limit, counted in {@code provider_rate_slots} per credential
 * (NSU-RN-11, NSU-RN-29). The SIEG publishes separate limits per endpoint and API key.
 */
public enum CaptureLane {
    /** {@code POST baixar-xml/nsu/lote} (60/min official). */
    NSU_BATCH,
    /** {@code POST baixar-xml/nsu} (3,000/min official) - incomplete batches and the start-point search. */
    NSU_SINGLE,
    /** {@code GET consultar-nsu} (no published limit). */
    NSU_RANGE,
    /** {@code POST baixar-xmls} of the period mode (2/min). */
    PERIOD_DOWNLOAD,
    /** {@code POST contar-xmls} of the period mode (5/min). */
    PERIOD_COUNT
}
