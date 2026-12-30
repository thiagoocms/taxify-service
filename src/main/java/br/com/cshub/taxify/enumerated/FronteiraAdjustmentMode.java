package br.com.cshub.taxify.enumerated;

/** How the fiscal sets the ICMS of a note or item by hand (Fronteira PE, "Ajustar ICMS"). */
public enum FronteiraAdjustmentMode {
    /** The ICMS becomes R$ 0,00. */
    ZERAR,
    /** The ICMS becomes the value the fiscal informed. */
    VALOR
}
