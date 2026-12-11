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
    XML_ILEGIVEL,
    /** XML format (spec 2026-12-10): the rectified CFOP of an item is an exit CFOP (5, 6 or 7). */
    CFOP_RETIFICADO_SAIDA,
    /** XML format: the rectified CFOP of an item is not a 4-digit entry CFOP. */
    CFOP_RETIFICADO_INVALIDO,
    /** XML format: the rectified file does not agree with the items stored for the note (XES-RN-10). */
    RETIFICADA_INCONSISTENTE;

    /** The i18n key of the screen text of the reason. */
    public String messageKey() {
        return "dominioExport.reason." + name();
    }
}
