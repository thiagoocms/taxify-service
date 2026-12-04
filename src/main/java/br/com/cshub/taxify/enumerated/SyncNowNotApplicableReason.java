package br.com.cshub.taxify.enumerated;

/** SNA-RN-05: why a source does not apply to the company - the first that fails, in this order. */
public enum SyncNowNotApplicableReason {
    SOURCE_DISABLED, NOT_IN_PLAN, NO_CERTIFICATE, UF_NOT_COVERED, NO_CREDENTIAL,
    /** Spec 2026-12-04 (state portal, section 13): the UF has no provider, the UF is off, or the company has no UF. */
    UF_WITHOUT_PROVIDER, UF_DISABLED, COMPANY_WITHOUT_UF,
    /** Spec 2026-12-04: the state portal of the UF is assisted only (the Fiscal or the extension sends the files). */
    ASSISTED_ONLY
}
