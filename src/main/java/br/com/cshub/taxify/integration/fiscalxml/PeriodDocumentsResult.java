package br.com.cshub.taxify.integration.fiscalxml;

/**
 * One side and window of a {@link PeriodDocumentType} in the period mode.
 *
 * @param persistedNew documents stored new (a key already known - from the NSU, the SEFAZ, an upload - is not)
 * @param parseErrors  files that could not be read or were refused
 * @param countFailed  the provider's count failed and the page was downloaded anyway (warning SIEG_COUNT_FAILED)
 * @param downloaded   whether a page was asked for (false = the count said there was nothing to bring)
 */
public record PeriodDocumentsResult(int persistedNew, int parseErrors, boolean countFailed, boolean downloaded) {

    public static final PeriodDocumentsResult NOTHING = new PeriodDocumentsResult(0, 0, false, false);
}
