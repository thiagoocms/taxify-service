package br.com.cshub.taxify.domain.dominioexport;

/**
 * Why a note of the filter does not go to the Domínio file (DOM-RN-04). The declaration order <b>is</b> the order of
 * precedence: a note gets the first reason that applies. {@link #XML_ILEGIVEL} is only known when the file is read, so
 * it shows in the export's CSV and never in the preview.
 */
public enum ExclusionReason {
    CANCELADA,
    EMISSAO_PROPRIA,
    RESUMO_SEM_XML_COMPLETO,
    SEM_XML,
    DIVERGENTE,
    SEM_REGRA,
    REGRA_INVALIDA,
    SEM_IDDEST,
    SEM_ACUMULADOR,
    XML_ILEGIVEL;

    /** The i18n key of the screen text of the reason. */
    public String messageKey() {
        return "dominioExport.reason." + name();
    }
}
