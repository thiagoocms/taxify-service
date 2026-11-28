package br.com.cshub.taxify.domain.capture.nsu;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The counters of a stream (NSU-RN-12), added up per batch and written in one upsert. Only quantities: never a CNPJ,
 * a key or a value (NSU-RN-36). Mutable on purpose - one instance per batch, never shared between threads.
 */
public final class NsuCounters {

    /** The columns of {@code capture_stream_daily_stats}, in order. */
    public static final List<String> COLUMNS = List.of("requests", "fetched", "stored_new", "duplicated", "events_stored",
            "unmatched", "unsupported_cfe", "unsupported_other", "parse_errors", "skipped_nsu", "discarded_too_old",
            "old_events_applied", "search_requests", "repositioned_nsus");

    public int requests;
    public int fetched;
    public int storedNew;
    public int duplicated;
    public int eventsStored;
    public int unmatched;
    public int unsupportedCfe;
    public int unsupportedOther;
    public int parseErrors;
    public int skippedNsu;
    public int discardedTooOld;
    public int oldEventsApplied;
    public int searchRequests;
    public int repositionedNsus;

    public NsuCounters copy() {
        NsuCounters copy = new NsuCounters();
        copy.add(this);
        return copy;
    }

    public void add(NsuCounters other) {
        requests += other.requests;
        fetched += other.fetched;
        storedNew += other.storedNew;
        duplicated += other.duplicated;
        eventsStored += other.eventsStored;
        unmatched += other.unmatched;
        unsupportedCfe += other.unsupportedCfe;
        unsupportedOther += other.unsupportedOther;
        parseErrors += other.parseErrors;
        skippedNsu += other.skippedNsu;
        discardedTooOld += other.discardedTooOld;
        oldEventsApplied += other.oldEventsApplied;
        searchRequests += other.searchRequests;
        repositionedNsus += other.repositionedNsus;
    }

    public Map<String, Integer> asColumns() {
        Map<String, Integer> columns = new LinkedHashMap<>();
        columns.put("requests", requests);
        columns.put("fetched", fetched);
        columns.put("stored_new", storedNew);
        columns.put("duplicated", duplicated);
        columns.put("events_stored", eventsStored);
        columns.put("unmatched", unmatched);
        columns.put("unsupported_cfe", unsupportedCfe);
        columns.put("unsupported_other", unsupportedOther);
        columns.put("parse_errors", parseErrors);
        columns.put("skipped_nsu", skippedNsu);
        columns.put("discarded_too_old", discardedTooOld);
        columns.put("old_events_applied", oldEventsApplied);
        columns.put("search_requests", searchRequests);
        columns.put("repositioned_nsus", repositionedNsus);
        return columns;
    }

    @Override
    public String toString() {
        return asColumns().toString();
    }
}
