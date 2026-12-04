package br.com.cshub.taxify.enumerated;

/** The sources of "Sincronizar agora" (spec 2026-12-03, SNA-RN-01), in the fixed order of the answer. */
public enum SyncNowSource {
    SIEG, SEFAZ_NFE, SEFAZ_CTE, ADN,
    /** Spec 2026-12-04 (state portal): only with the import ceiling on; never started by the server in phase 1. */
    STATE_PORTAL
}
