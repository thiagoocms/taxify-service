package br.com.cshub.taxify.enumerated;

/** Life of a catalog entry (FM-RN-01): only {@link #CONFIRMED} ones reach the firms. */
public enum ObligationTypeStatus {
    DRAFT,
    CONFIRMED,
    RETIRED
}
