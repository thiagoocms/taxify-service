package br.com.cshub.taxify.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    /**
     * Slice of primary keys for {@link #fetchInOrder}: a unique key is estimated at one row per value even past the
     * dive limit, so the plan stays a range on the key with fewer round trips.
     */
    public static final int KEY_SIZE = 500;

    private InListChunks() {
    }

    public static <I, R> List<R> query(Collection<I> ids, Function<List<I>, List<R>> query) {
        return query(ids, SIZE, query);
    }

    /** {@link #query(Collection, Function)} in slices of at most {@code size} ids. */
    public static <I, R> List<R> query(Collection<I> ids, int size, Function<List<I>, List<R>> query) {
        // Distinct: an id repeated across two slices would be counted twice by callers that merge per company.
        List<I> all = new ArrayList<>(new LinkedHashSet<>(ids));
        if (all.size() <= size) {
            return query.apply(all);
        }
        List<R> rows = new ArrayList<>();
        for (int from = 0; from < all.size(); from += size) {
            rows.addAll(query.apply(all.subList(from, Math.min(from + size, all.size()))));
        }
        return rows;
    }

    /**
     * The rows of the given primary keys, in slices of {@link #KEY_SIZE}, in the order of {@code ids} (a key without
     * a row is skipped): the second step of a read that first finds the keys in a covering index.
     */
    public static <I, R> List<R> fetchInOrder(List<I> ids, Function<List<I>, List<R>> fetch, Function<R, I> idOf) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<I, R> byId = new HashMap<>();
        for (R row : query(ids, KEY_SIZE, fetch)) {
            byId.put(idOf.apply(row), row);
        }
        return new LinkedHashSet<>(ids).stream().map(byId::get).filter(Objects::nonNull).toList();
    }
}
