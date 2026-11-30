package br.com.cshub.taxify.integration.fiscalxml;

/**
 * @param countFailed         the provider's count of what it has (SIEG's contar-xmls) failed and the download went on
 *                            anyway - the stage ends with the warning SIEG_COUNT_FAILED on the capture panel (CP-RN-10)
 * @param serviceInvoiceCount the provider's NFS-e count for the same side and window, when this sync counted (SIEG's
 *                            contar-xmls breaks the count down by type); null = not counted this time. The daily NFS-e
 *                            check reuses it instead of asking again (A1).
 * @param cteCount            the provider's CT-e count for the same side and window, when this sync counted (the same
 *                            answer); null = not counted this time. The period CT-e stage reuses it.
 * @param nfceCount           the same for the NFC-e
 */
public record FiscalXmlSyncResult(
        int persistedNew,
        int duplicated,
        int parseErrors,
        boolean countFailed,
        Integer serviceInvoiceCount,
        Integer cteCount,
        Integer nfceCount
) {

    public FiscalXmlSyncResult(int persistedNew, int duplicated, int parseErrors, boolean countFailed, Integer serviceInvoiceCount) {
        this(persistedNew, duplicated, parseErrors, countFailed, serviceInvoiceCount, null, null);
    }

    /** The count of {@code type} this sync got for free (null = not counted). */
    public Integer countOf(PeriodDocumentType type) {
        return type == PeriodDocumentType.CTE ? cteCount : nfceCount;
    }

    public FiscalXmlSyncResult(int persistedNew, int duplicated, int parseErrors) {
        this(persistedNew, duplicated, parseErrors, false, null);
    }

    public FiscalXmlSyncResult(int persistedNew, int duplicated, int parseErrors, boolean countFailed) {
        this(persistedNew, duplicated, parseErrors, countFailed, null);
    }
}
