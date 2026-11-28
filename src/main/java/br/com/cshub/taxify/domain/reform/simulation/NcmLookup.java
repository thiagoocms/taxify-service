package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.enumerated.NcmSituation;

/**
 * The NCM of a simulation in the NCM table (F2) on the date of CA-RN-04 (CA-RN-06). Without the table: {@code NOT_CHECKED}.
 * The NCM never changes the calculation (P-CA-09).
 */
public record NcmLookup(NcmSituation situation, String code, String description, String tableVersionLabel) {

    public static NcmLookup notInformed() {
        return new NcmLookup(NcmSituation.NOT_INFORMED, null, null, null);
    }

    public static NcmLookup notChecked(String code) {
        return new NcmLookup(NcmSituation.NOT_CHECKED, code, null, null);
    }
}
