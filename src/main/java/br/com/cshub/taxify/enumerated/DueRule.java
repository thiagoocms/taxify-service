package br.com.cshub.taxify.enumerated;

/** How the deadline of an obligation is found (FM-RN-04). The rule itself is catalog data, never code. */
public enum DueRule {
    /** A day of the deadline month (the last day when the month is shorter). */
    FIXED_DAY,
    /** The last business day of the deadline month. */
    LAST_BUSINESS_DAY,
    /** The deadline comes from the data (Fronteira: the e-Fisco extract); without it there is no deadline. */
    FROM_SOURCE
}
