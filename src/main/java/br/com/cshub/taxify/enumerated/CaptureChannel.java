package br.com.cshub.taxify.enumerated;

/** Os canais de captura de uma empresa no painel (CP-RN-05; SEFAZ_CTE, CTD-RN-21). */
public enum CaptureChannel {
    SIEG, SEFAZ, ADN, SEFAZ_CTE,
    /** Spec 2026-12-04 (PES-RN-14): the outgoing notes of the state portal; never in the overall status. */
    STATE_PORTAL
}
