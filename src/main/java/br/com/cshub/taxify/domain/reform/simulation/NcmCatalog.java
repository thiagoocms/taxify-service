package br.com.cshub.taxify.domain.reform.simulation;

import java.time.LocalDate;

/**
 * Port to the NCM table (spec 2026-11-27, F2): the situation of one NCM on a date (CA-RN-06). Without the table the
 * answer is {@code NOT_CHECKED}. At most one light query per call (the catalog's signature, CA-RN-11).
 */
public interface NcmCatalog {

    NcmLookup check(String ncm, LocalDate date);
}
