package br.com.cshub.taxify.service.reform;

import br.com.cshub.taxify.domain.reform.simulation.NcmCatalog;
import br.com.cshub.taxify.domain.reform.simulation.NcmLookup;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * The NCM table while the F2 ({@code ncm_codes}) does not exist in the Taxify: every NCM is {@code NOT_CHECKED}
 * (CA-RN-06, CA-CA-02). No query. Replaced by the F2's catalog when it is implemented.
 */
@Component
public class UnavailableNcmCatalog implements NcmCatalog {

    @Override
    public NcmLookup check(String ncm, LocalDate date) {
        return NcmLookup.notChecked(ncm);
    }
}
