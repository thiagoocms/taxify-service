package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.enumerated.ObligationMode;
import br.com.cshub.taxify.enumerated.ObligationSettingMode;
import br.com.cshub.taxify.enumerated.TaxRegime;

import java.util.Locale;
import java.util.Set;

/**
 * Whether an obligation applies to a company in a competence (FM-RN-02, FM-RN-03), pure. A firm's setting
 * ({@code ALWAYS}/{@code NEVER}) decides first; then an {@code OPT_IN} obligation does not enter; then every filled
 * filter has to match. Without a regime in the competence only the obligations with no regime filter enter.
 */
public final class ObligationApplicability {

    private ObligationApplicability() {
    }

    /** What the catalog entry filters by; an empty/null filter does not restrict. */
    public record Filters(Set<TaxRegime> regimes, String uf, String cityCode, String requiresStateRegistrationUf,
                          ObligationMode defaultMode) {
    }

    /** The registration data of the company the filters read. */
    public record CompanyFacts(String uf, String cityCode, Set<String> stateRegistrationUfs) {
    }

    /**
     * @param regime  the regime in the competence (null = none)
     * @param setting the setting valid in the competence (null = none)
     */
    public static boolean applies(Filters filters, CompanyFacts company, TaxRegime regime, ObligationSettingMode setting) {
        if (setting == ObligationSettingMode.NEVER) {
            return false;
        }
        if (setting == ObligationSettingMode.ALWAYS) {
            return true;
        }
        if (filters.defaultMode() == ObligationMode.OPT_IN) {
            return false;
        }
        return matchesRegime(filters, regime) && matches(filters.uf(), company.uf())
                && matches(filters.cityCode(), company.cityCode()) && matchesRegistration(filters, company);
    }

    private static boolean matchesRegime(Filters filters, TaxRegime regime) {
        return filters.regimes() == null || filters.regimes().isEmpty() || (regime != null && filters.regimes().contains(regime));
    }

    private static boolean matches(String filter, String value) {
        return filter == null || filter.isBlank() || filter.equalsIgnoreCase(value == null ? "" : value.strip());
    }

    private static boolean matchesRegistration(Filters filters, CompanyFacts company) {
        String uf = filters.requiresStateRegistrationUf();
        return uf == null || uf.isBlank() || company.stateRegistrationUfs().contains(uf.toUpperCase(Locale.ROOT));
    }
}
