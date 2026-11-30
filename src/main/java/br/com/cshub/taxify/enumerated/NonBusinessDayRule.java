package br.com.cshub.taxify.enumerated;

/** What a {@link DueRule#FIXED_DAY} deadline does when it falls on a day that is not a business day (FM-RN-04). */
public enum NonBusinessDayRule {
    /** The first business day after. */
    NEXT,
    /** The last business day before. */
    PREVIOUS,
    /** The date stays as it is. */
    NONE
}
