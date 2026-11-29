package br.com.cshub.taxify.enumerated;

import java.util.Arrays;
import java.util.Optional;

/**
 * The closed list of what a Taxify plan version may limit or include (CC-RN-01a): only what the code already counts or
 * checks. The console turns modules on and off and sets the numbers; it never creates an item - a new one enters by
 * code. {@code REPORTS} and {@code MULTI_USER_ACCESS} are left out on purpose: nothing checks them ({@code MAX_USERS}
 * covers the multi-user access). In delivery 1 none of them changes a firm's access: they are showcase and contract.
 * The labels shown to the firm are {@code plan.feature.<code>} in messages_pt/en.
 */
public enum PlanFeature {
    /** Companies in use (F1-RN-10a, PlanLimitService). */
    MAX_COMPANIES(PlanFeatureKind.LIMIT),
    /** Users in use (F1-RN-10a, PlanLimitService). */
    MAX_USERS(PlanFeatureKind.LIMIT),
    FISCAL_XML_IMPORT(PlanFeatureKind.MODULE),
    SIEG_INTEGRATION(PlanFeatureKind.MODULE),
    SEFAZ_INTEGRATION(PlanFeatureKind.MODULE),
    SEFAZ_MANIFESTATION(PlanFeatureKind.MODULE),
    NFSE_NATIONAL_INTEGRATION(PlanFeatureKind.MODULE),
    INVOICE_AUDIT(PlanFeatureKind.MODULE);

    private final PlanFeatureKind kind;

    PlanFeature(PlanFeatureKind kind) {
        this.kind = kind;
    }

    public PlanFeatureKind kind() {
        return kind;
    }

    public boolean isModule() {
        return kind == PlanFeatureKind.MODULE;
    }

    /** The module with this code; empty for an unknown code or a limit. */
    public static Optional<PlanFeature> module(String code) {
        return Arrays.stream(values()).filter(feature -> feature.isModule() && feature.name().equals(code)).findFirst();
    }
}
