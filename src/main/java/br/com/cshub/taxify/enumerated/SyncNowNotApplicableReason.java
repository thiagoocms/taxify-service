package br.com.cshub.taxify.enumerated;

/** SNA-RN-05: why a source does not apply to the company - the first that fails, in this order. */
public enum SyncNowNotApplicableReason {
    SOURCE_DISABLED, NOT_IN_PLAN, NO_CERTIFICATE, UF_NOT_COVERED, NO_CREDENTIAL
}
