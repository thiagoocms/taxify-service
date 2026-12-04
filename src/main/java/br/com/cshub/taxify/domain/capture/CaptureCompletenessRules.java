package br.com.cshub.taxify.domain.capture;

import br.com.cshub.taxify.config.ClockConfig;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * "Everything of this company is already in Taxify?" (spec 2026-11-30, CMP-RN-01 to 10, 13, 14 and 16): pure rules, no I/O.
 * They compare, for each type (NF-e, NFC-e, CT-e, NFS-e) and month, what Taxify holds (any origin, no repetition) with the
 * largest total an integration informs (today only the SIEG {@code contar-xmls}), inside the window that total covers.
 * The result carries the numbers; the texts (memory, reasons, the summary sentence) are written by the caller from them.
 * Not a tax rule: a count of documents.
 */
public final class CaptureCompletenessRules {

    private CaptureCompletenessRules() {
    }

    public enum Type { NFE, NFCE, CTE, NFSE }

    /** {@code RECEIVED}/{@code ISSUED}: the side of the SIEG filter; {@code BOTH}: CT-e and NFS-e, only the total compares. */
    public enum Side { RECEIVED, ISSUED, BOTH, OTHER_ROLES }

    public enum Status { COMPLETE, MISSING, NOT_GUARANTEED, NO_REFERENCE }

    /** What the company is in the document, as the count sees it: the issuer, the recipient, or any other participation. */
    public enum Role { ISSUER, RECIPIENT, OTHER }

    /** Why a line has no reference (a closed list: the front and the memory choose the text from it). */
    public enum ReasonCode { NOT_USING_SIEG, NO_COUNT, OTHER_VERIFICATION, INCOMPLETE_SUM, DIFFERENT_WINDOWS }

    public enum Origin { SIEG_PERIOD, SIEG_NSU, SEFAZ, ADN, UPLOAD, STATE_PORTAL_PE, OTHER }

    public enum SignalChannel { SIEG_NSU, SEFAZ, SEFAZ_CTE }

    public enum SignalKind { GAP, READ_FAILURES, UP_TO_DATE, BEHIND, UNKNOWN }

    // ------------------------------------------------------------------ the facts

    /**
     * One row of the provider's counts ({@code capture_period_counts}): the type, the side of the filter, the month, the
     * window it was counted in ({@code windowFrom}/{@code windowTo}, the NF-e rows only; a closed month without window is the
     * whole month, null when there is none), the total and when it was counted.
     */
    public record ProviderCount(Type type, Side side, YearMonth month, LocalDate windowFrom, LocalDate windowTo,
                                Integer total, LocalDateTime countedAt, boolean closed) {
    }

    /**
     * What Taxify holds: {@code side} is the window the count was made in (the NF-e row of that side and month); null =
     * the civil month (CMP-RN-14).
     */
    public record Present(Type type, Side side, YearMonth month, Role role, long count) {
    }

    /** Per window, type and role, the distinct documents of each origin and those SIEG delivered in any mode (detail only). */
    public record OriginCounts(Type type, Side side, YearMonth month, Role role, Map<Origin, Integer> byOrigin, int siegAny) {
    }

    public record Signal(SignalChannel channel, SignalKind kind, Long from, Long to, Integer count) {
        boolean breaksGuarantee() {
            return kind == SignalKind.GAP || kind == SignalKind.READ_FAILURES;
        }
    }

    /**
     * @param siegRow    the company has the SIEG control row
     * @param entitled   the plan has the SIEG integration (without it there is no reference)
     * @param civil      the civil-month counts (the detail loads them; null = not loaded, the lines without window show no number)
     * @param origins    the detail's origin counts (null = list)
     */
    public record Facts(boolean siegRow, boolean entitled, YearMonth current, LocalDateTime now, int freshHours, int matchMinutes,
                        List<ProviderCount> counts, List<Present> presents, List<Present> civil, List<OriginCounts> origins,
                        List<Signal> signals) {

        /** The detail's extras: the civil months and the origins (CMP-RN-13, 14). */
        public Facts withDetail(List<Present> civilCounts, List<OriginCounts> originCounts) {
            return new Facts(siegRow, entitled, current, now, freshHours, matchMinutes, counts, presents, civilCounts, originCounts,
                    signals);
        }

        public Facts withPresents(List<Present> held) {
            return new Facts(siegRow, entitled, current, now, freshHours, matchMinutes, counts, held, civil, origins, signals);
        }

        public Facts withSignals(List<Signal> all) {
            return new Facts(siegRow, entitled, current, now, freshHours, matchMinutes, counts, presents, civil, origins, all);
        }
    }

    // ------------------------------------------------------------------ the result

    public record Basis(int total, Integer issued, Integer received, LocalDateTime countedAt) {
    }

    /** CMP-RN-09: SIEG informs {@code reference}, delivered {@code siegDelivered}; {@code otherOrigin} came from elsewhere. */
    public record Notice(int reference, int siegDelivered, int otherOrigin) {
    }

    /**
     * @param present  null when the line has no window to count in (and the civil month was not loaded)
     * @param status   null on the informative line of the other participations
     * @param missing  {@code max(0, reference - present)}
     */
    public record Row(Type type, Side side, YearMonth month, LocalDate windowFrom, LocalDate windowTo, Integer present,
                      Basis reference, int missing, Status status, ReasonCode reason, Map<Origin, Integer> bySource,
                      Integer siegDelivered, Notice notice, boolean referenceStale, boolean civilMonth) {
    }

    public record Missing(Type type, Side side, YearMonth month, int count) {
    }

    public record Result(Status status, int missingTotal, List<Missing> missing, List<Row> rows, List<Signal> signals) {
    }

    // ------------------------------------------------------------------ the rules

    public static Result evaluate(Facts facts) {
        List<Row> rows = new ArrayList<>(rowsOf(facts, facts.current(), false));
        YearMonth previous = facts.current().minusMonths(1);
        if (hasClosedNfe(facts, previous)) {
            rows.addAll(rowsOf(facts, previous, true));
        }
        List<Missing> missing = rows.stream().filter(row -> row.status() == Status.MISSING)
                .map(row -> new Missing(row.type(), row.side(), row.month(), row.missing())).toList();
        return new Result(statusOf(rows, facts.signals()), missing.stream().mapToInt(Missing::count).sum(), missing,
                List.copyOf(rows), facts.signals());
    }

    /** CMP-RN-10: MISSING, then NOT_GUARANTEED (a gap or reading failures), then NO_REFERENCE (no line with reference). */
    static Status statusOf(List<Row> rows, List<Signal> signals) {
        if (rows.stream().anyMatch(row -> row.status() == Status.MISSING)) {
            return Status.MISSING;
        }
        if (signals.stream().anyMatch(Signal::breaksGuarantee)) {
            return Status.NOT_GUARANTEED;
        }
        boolean anyReference = rows.stream().anyMatch(row -> row.status() == Status.COMPLETE);
        return anyReference ? Status.COMPLETE : Status.NO_REFERENCE;
    }

    /** CMP-RN-02: the SIEG total covers up to the UTC day it was counted; the window's end moves on when the count fails. */
    /** The days of SIEG a count covers: from the window's start to the effective end, both included (CMP-RN-02). */
    public record Span(LocalDate from, LocalDate to) {
    }

    /** The span the NF-e row's total covers; null when the row has no window. */
    public static Span spanOf(ProviderCount nfe) {
        if (nfe == null || nfe.windowFrom() == null || nfe.windowTo() == null) {
            return null;
        }
        return new Span(nfe.windowFrom(), effectiveEnd(nfe.windowTo(), nfe.countedAt()));
    }

    public static LocalDate effectiveEnd(LocalDate windowEnd, LocalDateTime countedAt) {
        if (windowEnd == null || countedAt == null) {
            return windowEnd;
        }
        LocalDate countedDay = countedAt.atZone(ClockConfig.RECIFE).withZoneSameInstant(ZoneOffset.UTC).toLocalDate();
        return countedDay.isBefore(windowEnd) ? countedDay : windowEnd;
    }

    private static boolean hasClosedNfe(Facts facts, YearMonth month) {
        return facts.entitled() && facts.counts().stream().anyMatch(count -> count.type() == Type.NFE && count.month().equals(month)
                && count.closed() && count.total() != null && sided(count.side()));
    }

    private static boolean sided(Side side) {
        return side == Side.RECEIVED || side == Side.ISSUED;
    }

    private static List<Row> rowsOf(Facts facts, YearMonth month, boolean previous) {
        List<Row> rows = new ArrayList<>();
        for (Side side : List.of(Side.RECEIVED, Side.ISSUED)) {
            ProviderCount nfe = find(facts, Type.NFE, side, month);
            if (!previous || (nfe != null && nfe.closed() && nfe.total() != null)) {
                rows.add(single(facts, Type.NFE, side, month));
            }
            if (side == Side.ISSUED) {
                otherRoles(facts, month).ifPresent(rows::add);
            }
        }
        rows.add(single(facts, Type.NFCE, Side.ISSUED, month));
        rows.add(single(facts, Type.NFCE, Side.RECEIVED, month));
        rows.add(both(facts, Type.CTE, month));
        rows.add(both(facts, Type.NFSE, month));
        // CMP-RN-05: the NFC-e of the received side only shows with a reference or notes; the closed month only with a reference
        rows.removeIf(row -> row.type() != Type.NFE && row.side() != Side.OTHER_ROLES
                && (previous ? row.status() == Status.NO_REFERENCE
                : row.type() == Type.NFCE && row.side() == Side.RECEIVED && !hasNumbers(row)));
        return rows;
    }

    private static boolean hasNumbers(Row row) {
        return row.reference() != null && row.reference().total() > 0 || row.present() != null && row.present() > 0;
    }

    private static ProviderCount find(Facts facts, Type type, Side side, YearMonth month) {
        return facts.counts().stream().filter(count -> count.type() == type && count.side() == side && count.month().equals(month))
                .findFirst().orElse(null);
    }

    // ---- NF-e and NFC-e: by side

    private static Row single(Facts facts, Type type, Side side, YearMonth month) {
        ProviderCount nfe = find(facts, Type.NFE, side, month);
        ProviderCount own = type == Type.NFE ? nfe : find(facts, type, side, month);
        Role role = side == Side.ISSUED ? Role.ISSUER : Role.RECIPIENT;
        Window window = window(facts, nfe);
        if (window == null) {
            return noWindow(facts, type, side, month, List.of(role), ReasonCode.NO_COUNT);
        }
        ReasonCode problem = problemOf(facts, type, own, nfe);
        int present = (int) sum(facts.presents(), type, side, month, List.of(role));
        Basis basis = problem != null ? null : new Basis(own.total(), null, null, own.countedAt());
        return line(facts, type, side, month, window, present, basis, problem, List.of(role));
    }

    /** A total only counts when SIEG gave it, and (NFC-e, CT-e, NFS-e) was counted with the NF-e of the side (CMP-RN-06). */
    private static ReasonCode problemOf(Facts facts, Type type, ProviderCount own, ProviderCount nfe) {
        if (own == null || own.total() == null) {
            return ReasonCode.NO_COUNT;
        }
        if (type != Type.NFE && !sameVerification(facts, own, nfe)) {
            return ReasonCode.OTHER_VERIFICATION;
        }
        return null;
    }

    private static boolean sameVerification(Facts facts, ProviderCount own, ProviderCount nfe) {
        if (own.countedAt() == null || nfe == null || nfe.countedAt() == null) {
            return false;
        }
        return Math.abs(Duration.between(own.countedAt(), nfe.countedAt()).toMinutes()) <= facts.matchMinutes();
    }

    // ---- CT-e and NFS-e: both sides, only the total compares

    private static Row both(Facts facts, Type type, YearMonth month) {
        ProviderCount nfeIssued = find(facts, Type.NFE, Side.ISSUED, month);
        ProviderCount nfeReceived = find(facts, Type.NFE, Side.RECEIVED, month);
        List<Role> anyRole = List.of(Role.ISSUER, Role.RECIPIENT, Role.OTHER);
        Window issuedWindow = window(facts, nfeIssued);
        Window receivedWindow = window(facts, nfeReceived);
        if (issuedWindow == null || receivedWindow == null) {
            return noWindow(facts, type, Side.BOTH, month, anyRole, ReasonCode.NO_COUNT);
        }
        ProviderCount issued = find(facts, type, Side.ISSUED, month);
        ProviderCount received = find(facts, type, Side.RECEIVED, month);
        ReasonCode problem = null;
        if (!issuedWindow.sameCountedWindow(receivedWindow)) {
            problem = ReasonCode.DIFFERENT_WINDOWS;
        } else if (issued == null || received == null || issued.total() == null || received.total() == null) {
            problem = ReasonCode.INCOMPLETE_SUM;
        } else if (!sameVerification(facts, issued, nfeIssued) || !sameVerification(facts, received, nfeReceived)) {
            problem = ReasonCode.OTHER_VERIFICATION;
        }
        // both sides were counted in the same window; the shorter coverage is the one the sum can be trusted for
        Side counted = issuedWindow.to().isAfter(receivedWindow.to()) ? Side.RECEIVED : Side.ISSUED;
        Window window = counted == Side.RECEIVED ? receivedWindow : issuedWindow;
        int present = (int) sum(facts.presents(), type, counted, month, anyRole);
        Basis basis = null;
        if (problem == null) {
            LocalDateTime countedAt = issued.countedAt() == null || received.countedAt() == null ? null
                    : issued.countedAt().isBefore(received.countedAt()) ? issued.countedAt() : received.countedAt();
            basis = new Basis(issued.total() + received.total(), issued.total(), received.total(), countedAt);
        }
        return line(facts, type, Side.BOTH, month, window, present, basis, problem, anyRole, counted);
    }

    private static Row line(Facts facts, Type type, Side side, YearMonth month, Window window, int present, Basis basis,
                            ReasonCode problem, List<Role> roles) {
        return line(facts, type, side, month, window, present, basis, problem, roles, side);
    }

    /** One line with a window; {@code windowSide} is where its counts were made (the side itself, or one of the two). */
    private static Row line(Facts facts, Type type, Side side, YearMonth month, Window window, int present, Basis basis,
                            ReasonCode problem, List<Role> roles, Side windowSide) {
        int missing = basis == null ? 0 : Math.max(0, basis.total() - present);
        Status status = basis == null ? Status.NO_REFERENCE : missing > 0 ? Status.MISSING : Status.COMPLETE;
        OriginSums origins = originsOf(facts, type, windowSide, month, roles);
        Notice notice = notice(type, basis, present, origins);
        boolean stale = basis != null && basis.countedAt() != null
                && Duration.between(basis.countedAt(), facts.now()).compareTo(Duration.ofHours(facts.freshHours())) > 0;
        return new Row(type, side, month, window.from(), window.to(), present, basis, missing, status, problem,
                origins == null ? null : origins.bySource(), origins == null || type != Type.NFE ? null : origins.siegAny(),
                notice, stale, false);
    }

    /** CMP-RN-09: the total is in Taxify, but SIEG itself delivered fewer than it informs - informative only. */
    private static Notice notice(Type type, Basis basis, int present, OriginSums origins) {
        if (type != Type.NFE || basis == null || origins == null || present < basis.total() || origins.siegAny() >= basis.total()) {
            return null;
        }
        return new Notice(basis.total(), origins.siegAny(), present - origins.siegAny());
    }

    /** CMP-RN-14: no count to compare with - the civil month's number, only when the detail loaded it. */
    private static Row noWindow(Facts facts, Type type, Side side, YearMonth month, List<Role> roles, ReasonCode reason) {
        ReasonCode why = !facts.entitled() || !facts.siegRow() ? ReasonCode.NOT_USING_SIEG : reason;
        Integer present = facts.civil() == null ? null : (int) sum(facts.civil(), type, null, month, roles);
        return new Row(type, side, month, month.atDay(1), month.atEndOfMonth(), present, null, 0, Status.NO_REFERENCE, why,
                null, null, null, false, true);
    }

    /** CMP-RN-01: the NF-e whose role is neither of the two sides (carrier, authorized in the XML...) - informative. */
    private static Optional<Row> otherRoles(Facts facts, YearMonth month) {
        Side counted = window(facts, find(facts, Type.NFE, Side.RECEIVED, month)) != null ? Side.RECEIVED : Side.ISSUED;
        Window window = window(facts, find(facts, Type.NFE, counted, month));
        long count = window == null ? sum(facts.civil() == null ? List.of() : facts.civil(), Type.NFE, null, month, List.of(Role.OTHER))
                : sum(facts.presents(), Type.NFE, counted, month, List.of(Role.OTHER));
        if (count <= 0) {
            return Optional.empty();
        }
        return Optional.of(new Row(Type.NFE, Side.OTHER_ROLES, month, window == null ? null : window.from(),
                window == null ? null : window.to(), (int) count, null, 0, null, null, null, null, null, false, window == null));
    }

    private static long sum(List<Present> presents, Type type, Side side, YearMonth month, List<Role> roles) {
        return presents.stream().filter(present -> present.type() == type && present.side() == side
                && present.month().equals(month) && roles.contains(present.role())).mapToLong(Present::count).sum();
    }

    // ---- origins (detail)

    private record OriginSums(Map<Origin, Integer> bySource, int siegAny) {
    }

    private static OriginSums originsOf(Facts facts, Type type, Side windowSide, YearMonth month, List<Role> roles) {
        if (facts.origins() == null) {
            return null;
        }
        Map<Origin, Integer> by = new EnumMap<>(Origin.class);
        int siegAny = 0;
        for (OriginCounts counts : facts.origins()) {
            if (counts.type() == type && counts.side() == windowSide && counts.month().equals(month) && roles.contains(counts.role())) {
                siegAny += counts.siegAny();
                counts.byOrigin().forEach((origin, count) -> {
                    if (count > 0) {
                        by.merge(origin, count, Integer::sum);
                    }
                });
            }
        }
        return new OriginSums(by, siegAny);
    }

    // ---- the window of a line

    /** The window the NF-e row of the side was counted in, as far as the total covers (CMP-RN-02). */
    private record Window(LocalDate from, LocalDate to, LocalDate countedTo, LocalDate countedFrom) {
        boolean sameCountedWindow(Window other) {
            return Objects.equals(countedFrom, other.countedFrom) && Objects.equals(countedTo, other.countedTo);
        }
    }

    private static Window window(Facts facts, ProviderCount nfe) {
        if (!facts.entitled() || !facts.siegRow() || nfe == null || nfe.windowFrom() == null || nfe.windowTo() == null) {
            return null;
        }
        return new Window(nfe.windowFrom(), effectiveEnd(nfe.windowTo(), nfe.countedAt()), nfe.windowTo(), nfe.windowFrom());
    }
}
