package br.com.cshub.taxify.enumerated;

/**
 * N2-RN-29: why an XML of the cursor capture was not read - a closed list, never the exception's text (which can quote
 * the XML). The first seven come from the {@code FiscalXmlEnvelopeReader} and the routing (before the distribution, so
 * the document may belong to no client); the last two from the storage of the batch.
 */
public enum ReadFailureReason {
    /** No bytes. */
    EMPTY_FILE,
    /** The XML parser failed. */
    NOT_XML,
    /** Valid XML of a type the reader does not know. */
    UNKNOWN_ROOT,
    /** An event without {@code chNFe}/{@code chCTe}. */
    EVENT_WITHOUT_KEY,
    /** An event without {@code dhEvento}. */
    EVENT_WITHOUT_DATE,
    /** An NF-e, NFC-e, CT-e or NFS-e without any reference date (NSU-RN-25). */
    DOCUMENT_WITHOUT_DATE,
    /** Looks like an NFS-e but the NFS-e parser gave nothing. */
    NFSE_UNPARSED,
    /** The document matched a company and the ingestion refused it. */
    INGESTION_REJECTED,
    /** Skipped in the isolation of a batch that kept failing to store (NSU-RN-08). */
    STORE_SKIPPED,
    /**
     * NSU-RN-10: an NSU of the batch the provider did not deliver (not even one by one). Skipped at once; the row (NSU
     * filled, no content) drives the reconsulta until it is found or expires.
     */
    NOT_DELIVERED
}
