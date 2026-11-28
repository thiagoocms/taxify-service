package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.enumerated.OfficialTableSituation;

import java.time.LocalDate;

/**
 * One version of the official cClassTrib table, as the Calculadora cites it (spec 2026-11-28, CA-RN-04 and CA-RN-08):
 * label, publication date and link, and the situation of TO-RN-08 (F1a) with the days since the last update.
 */
public record ClassTableVersion(String versionLabel, LocalDate publishedOn, String sourceUrl,
                                OfficialTableSituation situation, int daysSinceUpdate) {

    public boolean isStale() {
        return situation == OfficialTableSituation.STALE;
    }
}
