package br.com.cshub.taxify.domain.stateportal;

import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.enumerated.StateProviderMode;

import java.util.Optional;
import java.util.Set;

/**
 * A state's way of bringing the companies' outgoing NF-e/NFC-e (spec 2026-12-04, PES-RN-01). Phase 1 has only the
 * assisted provider of PE; the session and search methods of phase 2 (section 13) enter with the first automatic one.
 */
public interface StateOutboundProvider {

    /** {@code STATE_PORTAL_<UF>}: the origin of the notes it brings. */
    String providerKey();

    /** The UF it serves, upper case. */
    String uf();

    StateProviderMode mode();

    /** The models it accepts ("55", "65"). */
    Set<String> models();

    /** Empty when it serves the company; otherwise a closed code of why not. */
    Optional<String> supports(CompanyFacts company);

    default DocumentSourceKey source() {
        return DocumentSourceKey.of(providerKey());
    }

    /** What a provider may look at in a company (no I/O). */
    record CompanyFacts(String uf, String stateRegistration) {
    }
}
