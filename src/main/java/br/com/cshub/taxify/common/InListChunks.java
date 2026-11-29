package br.com.cshub.taxify.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

/**
 * Runs a query with an {@code IN (:ids)} list in slices of at most {@link #SIZE} ids and concatenates the rows.
 *
 * <p>Past {@code eq_range_index_dive_limit} (200 by default) values in an {@code IN} list the MySQL optimizer stops
 * reading the index to estimate the rows and guesses from the statistics: with the ~300 companies of a firm it picked a
 * full scan of {@code fiscal_documents} or every NFC-e of every firm for the assessment. In slices the estimate is
 * exact and the plan uses the range of each company. Only for queries whose rows are per id (grouped by the id or
 * filtered by it): the concatenation is then the same answer as one query with every id.
 */
public final class InListChunks {

    /** Well below the default {@code eq_range_index_dive_limit} (200). */
    public static final int SIZE = 100;

    private InListChunks() {
    }

    public static <I, R> List<R> query(Collection<I> ids, Function<List<I>, List<R>> query) {
        // Distinct: an id repeated across two slices would be counted twice by callers that merge per company.
        List<I> all = new ArrayList<>(new java.util.LinkedHashSet<>(ids));
        if (all.size() <= SIZE) {
            return query.apply(all);
        }
        List<R> rows = new ArrayList<>();
        for (int from = 0; from < all.size(); from += SIZE) {
            rows.addAll(query.apply(all.subList(from, Math.min(from + SIZE, all.size()))));
        }
        return rows;
    }
}
