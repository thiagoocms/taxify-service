package br.com.cshub.taxify.enumerated;

/**
 * What a fiscal XML is, read only far enough to route it (NSU-RN-04): the four document types the Taxify stores, an
 * event, a CF-e (received and ignored), another fiscal model the Taxify does not keep (CT-e OS, model 67, and the
 * like) and a file that does not open or is no fiscal XML.
 */
public enum FiscalXmlKind {
    NFE, NFCE, CTE, NFSE, EVENT, CFE, UNSUPPORTED, UNREADABLE;

    public boolean isDocument() {
        return this == NFE || this == NFCE || this == CTE || this == NFSE;
    }
}
