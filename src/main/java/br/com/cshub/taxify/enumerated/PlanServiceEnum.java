package br.com.cshub.taxify.enumerated;

/**
 * Services a plan includes. Note import: {@link #FISCAL_XML_IMPORT} puts the company in the
 * automatic import; the source comes from the integrations on the same plan -
 * {@link #SIEG_INTEGRATION}, {@link #SEFAZ_INTEGRATION} or both.
 */
public enum PlanServiceEnum {
    FISCAL_XML_IMPORT,
    INVOICE_AUDIT,
    SIEG_INTEGRATION,
    MULTI_USER_ACCESS,
    REPORTS,
    /** Capture straight from SEFAZ (NFeDistribuicaoDFe) with the company's A1 certificate. */
    SEFAZ_INTEGRATION,
    /**
     * Recipient's manifestation: Taxify sends the Ciência da Operação for the entries SEFAZ hands over
     * only as a summary, then fetches their full XML. Works on top of the SEFAZ capture.
     */
    SEFAZ_MANIFESTATION,
    /** NFS-e capture from the Ambiente Nacional (Sistema Nacional NFS-e) with the company's A1 certificate. */
    NFSE_NATIONAL_INTEGRATION,
    /** Month closing board (spec 2026-11-30-fechamento-mes-etapas-4-a-6, FM-RN-17): obligations, deadlines and the entry sheet. */
    MONTH_CLOSING;

    /** Whether a plan with these services imports notes from this source (SIEG or SEFAZ integration). */
    public static boolean importsFrom(java.util.Collection<PlanServiceEnum> services, PlanServiceEnum source) {
        return services != null && services.contains(FISCAL_XML_IMPORT) && services.contains(source);
    }

    /** Whether a plan with these services sends the Ciência da Operação (needs the SEFAZ capture too). */
    public static boolean manifests(java.util.Collection<PlanServiceEnum> services) {
        return importsFrom(services, SEFAZ_INTEGRATION) && services.contains(SEFAZ_MANIFESTATION);
    }
}
