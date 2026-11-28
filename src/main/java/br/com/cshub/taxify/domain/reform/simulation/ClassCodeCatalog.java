package br.com.cshub.taxify.domain.reform.simulation;

/**
 * Port to the official cClassTrib catalog (spec 2026-11-27, F1a, TO-RN-07 and TO-RN-11): what the activated versions
 * say about one code. The Calculadora (CA-RN-04) depends only on this; the F1a's {@code OfficialCatalog} implements it
 * when the official table exists. At most one light query per call (the catalog's signature, CA-RN-11).
 */
public interface ClassCodeCatalog {

    /** The code's rows in the activated versions, or {@link ClassCodeLookup#noTable()} / {@link ClassCodeLookup#unknown}. */
    ClassCodeLookup lookup(String classCode);
}
