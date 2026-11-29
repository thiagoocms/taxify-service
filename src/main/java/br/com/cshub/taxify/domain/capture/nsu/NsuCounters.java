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
            "old_events_applied", "search_requests", "repositioned_nsus", "ticks", "ticks_up_to_date", "period_events_found",
            "unsupported_cte_os", "read_failures_resolved");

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
    /** N2-RN-42: scheduled cycles of the day and those that ended up to date (C5). */
    public int ticks;
    public int ticksUpToDate;
    /** N2-RN-07: new events older than 24 h stored by the period mode's sweep (C3). */
    public int periodEventsFound;
    /** N2-RN-42: CT-e OS (model 67) apart from {@code unsupportedOther}, and the read failures a reprocess resolved. */
    public int unsupportedCteOs;
    public int readFailuresResolved;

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
        ticks += other.ticks;
        ticksUpToDate += other.ticksUpToDate;
        periodEventsFound += other.periodEventsFound;
        unsupportedCteOs += other.unsupportedCteOs;
        readFailuresResolved += other.readFailuresResolved;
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
        columns.put("ticks", ticks);
        columns.put("ticks_up_to_date", ticksUpToDate);
        columns.put("period_events_found", periodEventsFound);
        columns.put("unsupported_cte_os", unsupportedCteOs);
        columns.put("read_failures_resolved", readFailuresResolved);
        return columns;
    }

    @Override
    public String toString() {
        return asColumns().toString();
    }
}
