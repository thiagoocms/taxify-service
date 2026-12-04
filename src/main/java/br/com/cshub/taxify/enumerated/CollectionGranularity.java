package br.com.cshub.taxify.enumerated;

/** PES-RN-20a: the period of one query on the portal - week, day or half a day. */
public enum CollectionGranularity {
    WEEK, DAY, HALF_DAY;

    /** The finer of the two (a company that had to go down starts there next time). */
    public static CollectionGranularity finer(CollectionGranularity a, CollectionGranularity b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
