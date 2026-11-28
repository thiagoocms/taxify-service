package br.com.cshub.taxify.service.reform;

import br.com.cshub.taxify.domain.reform.simulation.ClassCodeCatalog;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeLookup;
import org.springframework.stereotype.Component;

/**
 * The cClassTrib catalog while the official table of the F1a (Parte A: {@code official_tables},
 * {@code ibs_cbs_class_codes}, {@code OfficialCatalog}) does not exist in the Taxify: no version activated, so every
 * simulation with a cClassTrib answers {@code NOT_CALCULATED} / {@code CLASS_TABLE_MISSING} (CA-RN-04, CA-CA-03).
 * No query. Replaced by the F1a's catalog when it is implemented.
 */
@Component
public class UnavailableClassCodeCatalog implements ClassCodeCatalog {

    @Override
    public ClassCodeLookup lookup(String classCode) {
        return ClassCodeLookup.noTable();
    }
}
