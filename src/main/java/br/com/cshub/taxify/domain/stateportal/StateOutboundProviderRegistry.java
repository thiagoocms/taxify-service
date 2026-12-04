package br.com.cshub.taxify.domain.stateportal;

import br.com.cshub.taxify.enumerated.StatePortalNotApplicableReason;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The providers by UF (spec 2026-12-04, PES-RN-01, 02). Pure: the enabled UFs come in, nothing is read here.
 */
public final class StateOutboundProviderRegistry {

    /** The provider of a company, or why there is none (never an error, never in the company's overall status). */
    public record Resolution(StateOutboundProvider provider, StatePortalNotApplicableReason reason) {

        public boolean applies() {
            return provider != null;
        }
    }

    private final Map<String, StateOutboundProvider> byUf = new LinkedHashMap<>();
    private final Supplier<Set<String>> enabledUfs;

    public StateOutboundProviderRegistry(Collection<StateOutboundProvider> providers, Set<String> enabledUfs) {
        this(providers, () -> enabledUfs);
    }

    /** @param enabledUfs read on each call (the setting may change at runtime in tests) */
    public StateOutboundProviderRegistry(Collection<StateOutboundProvider> providers, Supplier<Set<String>> enabledUfs) {
        for (StateOutboundProvider provider : providers) {
            if (byUf.put(provider.uf().toUpperCase(Locale.ROOT), provider) != null) {
                throw new IllegalArgumentException("two providers for one UF");
            }
        }
        this.enabledUfs = enabledUfs;
    }

    /** PES-RN-02: from {@code companies.uf}, without blanks and in upper case. */
    public Resolution resolve(String companyUf) {
        String uf = normalize(companyUf);
        if (uf == null) {
            return new Resolution(null, StatePortalNotApplicableReason.COMPANY_WITHOUT_UF);
        }
        StateOutboundProvider provider = byUf.get(uf);
        if (provider == null) {
            return new Resolution(null, StatePortalNotApplicableReason.UF_WITHOUT_PROVIDER);
        }
        if (!enabledUfs.get().contains(uf)) {
            return new Resolution(null, StatePortalNotApplicableReason.UF_DISABLED);
        }
        return new Resolution(provider, null);
    }

    /** The provider of a UF, enabled or not (the route's {uf}). */
    public Optional<StateOutboundProvider> byUf(String uf) {
        String normalized = normalize(uf);
        return Optional.ofNullable(normalized == null ? null : byUf.get(normalized));
    }

    public boolean enabled(String uf) {
        String normalized = normalize(uf);
        return normalized != null && enabledUfs.get().contains(normalized);
    }

    public static String normalize(String uf) {
        if (uf == null) {
            return null;
        }
        String value = uf.replaceAll("\\s", "").toUpperCase(Locale.ROOT);
        return value.isEmpty() ? null : value;
    }
}
