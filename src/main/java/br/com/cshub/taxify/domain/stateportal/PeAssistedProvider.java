package br.com.cshub.taxify.domain.stateportal;

import br.com.cshub.taxify.enumerated.StateProviderMode;

import java.util.Optional;
import java.util.Set;

/**
 * PE's e-Fisco in the assisted mode (spec 2026-12-04, PES-RN-01, 05 to 12): the Fiscal (or the collector extension in
 * his browser) downloads the ZIPs and sends them; the Taxify never calls the portal for the notes (reCAPTCHA, LEV-PE).
 */
public final class PeAssistedProvider implements StateOutboundProvider {

    public static final String KEY = "STATE_PORTAL_PE";
    public static final String UF = "PE";
    public static final String NFE = "55";
    public static final String NFCE = "65";

    @Override
    public String providerKey() {
        return KEY;
    }

    @Override
    public String uf() {
        return UF;
    }

    @Override
    public StateProviderMode mode() {
        return StateProviderMode.ASSISTED;
    }

    @Override
    public Set<String> models() {
        return Set.of(NFE, NFCE);
    }

    @Override
    public Optional<String> supports(CompanyFacts company) {
        return Optional.empty();
    }
}
