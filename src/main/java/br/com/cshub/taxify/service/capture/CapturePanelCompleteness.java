package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Facts;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Present;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.ProviderCount;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Result;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Row;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Side;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Signal;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.SignalChannel;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.SignalKind;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Status;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Type;
import br.com.cshub.taxify.dto.capture.CaptureCompanyDTO;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CapturePanelRepository;
import br.com.cshub.taxify.repository.CapturePanelRepository.CompanyRow;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The capture panel's completeness (spec 2026-11-30): loads what the rules need with a fixed number of queries for the whole
 * scope (the provider's counts, the notes inside each window, the NSU of the firms), runs
 * {@link CaptureCompletenessRules} for a company, and writes the texts of the answer. Off by default
 * ({@code TAXIFY_CAPTURE_PANEL_COMPLETENESS_ENABLED}); a failure here never reaches the panel - the caller falls back to the
 * old rule (the {@code capture.panel.completeness.failed} log carries only the class of the error).
 */
@Component
public class CapturePanelCompleteness {

    private static final Logger log = LoggerFactory.getLogger(CapturePanelCompleteness.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter SHORT_DATE_TIME = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    /** CMP-RN-05: how many types the sentence names before the ellipsis. */
    private static final int SENTENCE_TYPES = 3;

    private final CapturePanelRepository repository;
    private final CapturePanelProperties properties;
    private final MessageService messages;
    private final Clock clock;
    /** The clock of the notes' audit dates (the JVM's zone), the one the day counters' build time is on. */
    private final Clock auditClock = Clock.systemDefaultZone();

    private NsuModeService nsuModeService;
    private CaptureStreamRepository streamRepository;
    private CaptureReadFailureRepository readFailureRepository;

    public CapturePanelCompleteness(CapturePanelRepository repository, CapturePanelProperties properties,
                                    MessageService messages, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.messages = messages;
        this.clock = clock;
    }

    @Autowired(required = false)
    public void setNsu(NsuModeService nsuModeService, CaptureStreamRepository streamRepository,
                       CaptureReadFailureRepository readFailureRepository) {
        this.nsuModeService = nsuModeService;
        this.streamRepository = streamRepository;
        this.readFailureRepository = readFailureRepository;
    }

    public boolean enabled() {
        return properties.isCompletenessEnabled();
    }

    // ------------------------------------------------------------------ loading (a fixed number of queries)

    /** What the scope's companies share: the provider's counts, the notes in the windows and the NSU signals of the firms. */
    public record Loaded(Map<UUID, List<ProviderCount>> counts, Map<UUID, List<Present>> presents,
                         Map<UUID, List<Signal>> firmSignals, LocalDateTime countedAt, Set<UUID> live) {

        /** When the company's numbers were counted: the counters' build, or null when they are counted now. */
        LocalDateTime countedAtOf(UUID companyId) {
            return countedAt == null || live.contains(companyId) ? null : countedAt;
        }
    }

    /** The months the panel shows (CP-RN-22): the current one and the closed one before it. */
    static List<YearMonth> months(YearMonth current) {
        return List.of(current, current.minusMonths(1));
    }

    /** Null when any of the new queries fails: the panel keeps the old rule (CMP-RN-11, CT-16). */
    public Loaded load(UUID firmId, UUID portfolioUserId, UUID companyId, Set<UUID> firmIds, LocalDateTime now) {
        long started = System.nanoTime();
        try {
            YearMonth current = YearMonth.from(now);
            CapturePanelRepository.ProviderCounts found = repository.providerCounts(firmId, portfolioUserId, companyId, months(current));
            Map<UUID, List<ProviderCount>> counts = found.byCompany();
            Held held = held(counts, found.countersAt());
            Map<UUID, List<Present>> presents = held.presents();
            Map<UUID, List<Signal>> signals = nsuSignals(firmIds);
            log.info("capture.panel.completeness firm={} companies={} presentRows={} ms={}", firmId == null ? "all" : firmId,
                    counts.size(), presents.values().stream().mapToInt(List::size).sum(), (System.nanoTime() - started) / 1_000_000);
            return new Loaded(counts, presents, signals, held.countedAt(), held.live());
        } catch (RuntimeException e) {
            log.warn("capture.panel.completeness.failed firm={} error={}", firmId == null ? "all" : firmId,
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /** The windows the NF-e totals were counted in (CMP-RN-02), each with the companies counted in it - in practice the month's and the closed month's. */
    private record Windows(List<CaptureCompletenessRules.Span> spans, List<CapturePanelRepository.WindowCompanies> windows) {
    }

    private static Windows windowsOf(Map<UUID, List<ProviderCount>> counts) {
        Map<CaptureCompletenessRules.Span, Set<UUID>> companiesBySpan = new LinkedHashMap<>();
        counts.forEach((company, list) -> list.forEach(count -> {
            CaptureCompletenessRules.Span span = count.type() == Type.NFE ? CaptureCompletenessRules.spanOf(count) : null;
            if (span != null) {
                companiesBySpan.computeIfAbsent(span, key -> new LinkedHashSet<>()).add(company);
            }
        }));
        List<CaptureCompletenessRules.Span> spans = List.copyOf(companiesBySpan.keySet());
        return new Windows(spans, spans.stream().map(span -> new CapturePanelRepository.WindowCompanies(span, companiesBySpan.get(span))).toList());
    }

    /** What the scope holds, how old that is ({@code countedAt}, null = counted now) and the companies counted live whatever the table says. */
    private record Held(Map<UUID, List<Present>> presents, LocalDateTime countedAt, Set<UUID> live) {
    }

    /**
     * What Taxify holds inside each window (CMP-RN-01, 02, 12). With the day counters on and built recently (at most three intervals ago)
     * the panel reads only them - a sum of a few rows per company, up to about 5 minutes old (decision of 2026-11-30) - and counts live
     * just the companies in {@code capture_count_stale} (their rebuild failed). Counters off, empty or old: everyone is counted live.
     */
    private Held held(Map<UUID, List<ProviderCount>> counts, LocalDateTime countersAt) {
        Windows windows = windowsOf(counts);
        boolean usable = properties.isCompletenessCountersEnabled() && countersAt != null && !windows.windows().isEmpty()
                && countersAt.isAfter(LocalDateTime.now(auditClock).minus(Duration.ofMillis(3 * properties.getCompletenessCountersDelayMs())));
        if (!usable) {
            return new Held(assemble(counts, windows.spans(), repository.presents(windows.windows())), null, Set.of());
        }
        CapturePanelRepository.CounterRead read = repository.presentsFromCounters(windows.windows());
        List<CapturePanelRepository.WindowCount> held = new ArrayList<>(read.counts().stream()
                .filter(count -> !read.stale().contains(count.companyId())).toList());
        List<CapturePanelRepository.WindowCompanies> live = windows.windows().stream()
                .map(window -> new CapturePanelRepository.WindowCompanies(window.span(),
                        window.companyIds().stream().filter(read.stale()::contains).toList()))
                .filter(window -> !window.companyIds().isEmpty()).toList();
        if (!live.isEmpty()) {
            // the window's index in the answer is the position in the list given: put it back in the full list's
            for (CapturePanelRepository.WindowCount count : repository.presents(live)) {
                held.add(new CapturePanelRepository.WindowCount(windows.spans().indexOf(live.get(count.window()).span()),
                        count.companyId(), count.type(), count.role(), count.count()));
            }
        }
        return new Held(assemble(counts, windows.spans(), held), countersAt, read.stale());
    }

    /** The counts of each window as the facts of each company's NF-e rows: the side and the month of the row the window belongs to. */
    private static Map<UUID, List<Present>> assemble(Map<UUID, List<ProviderCount>> counts, List<CaptureCompletenessRules.Span> spans,
                                                     List<CapturePanelRepository.WindowCount> windowCounts) {
        Map<Integer, Map<UUID, List<CapturePanelRepository.WindowCount>>> byWindow = new HashMap<>();
        for (CapturePanelRepository.WindowCount count : windowCounts) {
            byWindow.computeIfAbsent(count.window(), key -> new HashMap<>()).computeIfAbsent(count.companyId(), key -> new ArrayList<>())
                    .add(count);
        }
        Map<UUID, List<Present>> presents = new HashMap<>();
        counts.forEach((company, list) -> list.forEach(count -> {
            CaptureCompletenessRules.Span span = count.type() == Type.NFE ? CaptureCompletenessRules.spanOf(count) : null;
            if (span == null) {
                return;
            }
            for (CapturePanelRepository.WindowCount inWindow : byWindow.getOrDefault(spans.indexOf(span), Map.of())
                    .getOrDefault(company, List.of())) {
                presents.computeIfAbsent(company, key -> new ArrayList<>()).add(new Present(inWindow.type(), count.side(), count.month(),
                        inWindow.role(), inWindow.count()));
            }
        }));
        return presents;
    }

    /** CMP-RN-08 (a): the firm's NSU stream (only in PARALLEL or NSU mode) - a gap or reading failures it cannot place on a company. */
    private Map<UUID, List<Signal>> nsuSignals(Set<UUID> firmIds) {
        Map<UUID, List<Signal>> signals = new HashMap<>();
        if (nsuModeService == null || streamRepository == null || firmIds.isEmpty()) {
            return signals;
        }
        Set<UUID> active = nsuModeService.modes(firmIds).entrySet().stream()
                .filter(entry -> entry.getValue() != NsuModeService.Mode.PERIOD).map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        Map<String, CaptureStreamRepository.Stream> streams = new HashMap<>();
        for (CaptureStreamRepository.Stream stream : streamRepository.findFirmStreams(active, "SIEG", "NSU")) {
            streams.put(stream.id(), stream);
        }
        Map<String, CaptureReadFailureRepository.OpenCounts> failures = readFailureRepository == null ? Map.of()
                : readFailureRepository.openCounts(streams.keySet(), clock.instant());
        for (CaptureStreamRepository.Stream stream : streams.values()) {
            List<Signal> firm = new ArrayList<>();
            if (stream.gapFrom() != null) {
                firm.add(new Signal(SignalChannel.SIEG_NSU, SignalKind.GAP, stream.gapFrom(), stream.gapTo(), null));
            }
            CaptureReadFailureRepository.OpenCounts open = failures.get(stream.id());
            if (open != null && open.open() > 0) {
                firm.add(new Signal(SignalChannel.SIEG_NSU, SignalKind.READ_FAILURES, null, null, open.open()));
            }
            signals.put(UUID.fromString(stream.scopeId()), firm);
        }
        return signals;
    }

    // ------------------------------------------------------------------ evaluating one company

    /** {@code countedAt}: when the numbers were counted (the counters' build) - null when counted now. */
    public record Evaluation(Facts facts, Result result, LocalDateTime countedAt) {
    }

    /** What the company's channels say about the plan and the A1 (CMP-RN-08: a channel off the plan or not set up shows no signal). */
    public record Channels(boolean siegEntitled, boolean sefazEntitled, boolean certificate, boolean cteEnabled) {
    }

    public Evaluation evaluate(Loaded loaded, CompanyRow row, Channels channels, LocalDateTime now) {
        List<Signal> signals = new ArrayList<>(loaded.firmSignals().getOrDefault(row.firmId(), List.of()));
        boolean sefaz = channels.sefazEntitled() && channels.certificate();
        direct(SignalChannel.SEFAZ, sefaz && row.sefazRow(), row.sefazUltNsu(), row.sefazMaxNsu()).ifPresent(signals::add);
        direct(SignalChannel.SEFAZ_CTE, sefaz && channels.cteEnabled() && row.cteRow(), row.cteUltNsu(), row.cteMaxNsu())
                .ifPresent(signals::add);
        Facts facts = new Facts(row.siegRow(), channels.siegEntitled(), YearMonth.from(now), now, properties.getSiegFreshHours(),
                properties.getCompletenessCountMatchMinutes(), loaded.counts().getOrDefault(row.companyId(), List.of()),
                loaded.presents().getOrDefault(row.companyId(), List.of()), null, null, signals);
        return new Evaluation(facts, CaptureCompletenessRules.evaluate(facts), loaded.countedAtOf(row.companyId()));
    }

    /** CMP-RN-08 (b): the queue of the SEFAZ distribution - {@code ult_nsu >= max_nsu} is up to date. */
    private static Optional<Signal> direct(SignalChannel channel, boolean active, Long last, Long max) {
        if (!active) {
            return Optional.empty();
        }
        SignalKind kind = last == null || max == null ? SignalKind.UNKNOWN : last >= max ? SignalKind.UP_TO_DATE : SignalKind.BEHIND;
        return Optional.of(new Signal(channel, kind, null, null, null));
    }

    /** The detail's extras (CMP-RN-13, 14): origins and civil months, one company. A failure leaves the list's evaluation. */
    public Evaluation withDetail(Evaluation evaluation, UUID companyId) {
        try {
            Facts facts = evaluation.facts();
            List<ProviderCount> windowed = facts.counts().stream()
                    .filter(count -> count.type() == Type.NFE && CaptureCompletenessRules.spanOf(count) != null).toList();
            List<CaptureCompletenessRules.Span> spans = windowed.stream().map(CaptureCompletenessRules::spanOf).distinct().toList();
            List<CaptureCompletenessRules.OriginCounts> origins = new ArrayList<>();
            for (CapturePanelRepository.WindowOrigins found : repository.origins(companyId, spans)) {
                windowed.stream().filter(count -> CaptureCompletenessRules.spanOf(count).equals(spans.get(found.window())))
                        .forEach(count -> origins.add(new CaptureCompletenessRules.OriginCounts(found.type(), count.side(), count.month(),
                                found.role(), found.byOrigin(), found.siegAny())));
            }
            // the detail is one company: its numbers are counted now, not read from the counters
            Map<UUID, List<ProviderCount>> own = Map.of(companyId, facts.counts());
            Windows windows = windowsOf(own);
            List<Present> now = assemble(own, windows.spans(), repository.presents(windows.windows())).getOrDefault(companyId, List.of());
            Facts detailed = facts.withPresents(now).withDetail(repository.civilMonthPresents(companyId, months(facts.current())), origins);
            return new Evaluation(detailed, CaptureCompletenessRules.evaluate(detailed), null);
        } catch (RuntimeException e) {
            log.warn("capture.panel.completeness.failed firm={} error={}", "detail", e.getClass().getSimpleName());
            return evaluation;
        }
    }

    /** The NF-e of a side and month in Taxify, when it was counted in a window (the situation's "imported", CMP-RN-11). */
    public static Integer present(Evaluation evaluation, Side side, YearMonth month) {
        if (evaluation == null) {
            return null;
        }
        return evaluation.result().rows().stream()
                .filter(row -> row.type() == Type.NFE && row.side() == side && row.month().equals(month) && !row.civilMonth())
                .map(Row::present).findFirst().orElse(null);
    }

    /** The NF-e of a side and month, for the detail's {@code siegDelivered}. */
    public static Integer siegDelivered(Evaluation evaluation, Side side, YearMonth month) {
        if (evaluation == null) {
            return null;
        }
        return evaluation.result().rows().stream()
                .filter(row -> row.type() == Type.NFE && row.side() == side && row.month().equals(month) && !row.civilMonth())
                .map(Row::siegDelivered).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ the answer

    /** The list shows the signals that matter at a glance; the detail shows them all (CMP-RN-08). */
    public CaptureCompanyDTO.Completeness dto(Evaluation evaluation, boolean detail) {
        Result result = evaluation.result();
        List<CaptureCompanyDTO.Signal> signals = result.signals().stream()
                .filter(signal -> detail || signal.kind() != SignalKind.UP_TO_DATE && signal.kind() != SignalKind.UNKNOWN)
                .map(this::signalDto).toList();
        return new CaptureCompanyDTO.Completeness(result.status().name(), sentence(result), result.missingTotal(), signals,
                detail ? result.rows().stream().map(this::rowDto).toList() : null, jvmOffset(evaluation.countedAt()));
    }

    private CaptureCompanyDTO.Signal signalDto(Signal signal) {
        String key = "capture.completeness.signal." + signal.channel().name() + "." + signal.kind().name();
        String text = switch (signal.kind()) {
            case GAP -> message(key, String.valueOf(signal.from()), String.valueOf(signal.to()));
            case READ_FAILURES -> message(key, String.valueOf(signal.count()));
            default -> message(key);
        };
        return new CaptureCompanyDTO.Signal(signal.channel().name(), signal.kind().name(), text);
    }

    /** "Faltam 2 NF-e recebidas e 1 CT-e, segundo o SIEG" - the first three types, then an ellipsis. */
    private String sentence(Result result) {
        return switch (result.status()) {
            case COMPLETE -> message("capture.completeness.text.complete");
            case NO_REFERENCE -> message("capture.completeness.text.no.reference");
            case NOT_GUARANTEED -> message("capture.completeness.text.not.guaranteed");
            case MISSING -> {
                List<String> items = result.missing().stream().limit(SENTENCE_TYPES).map(this::missingItem).toList();
                String list = joinWithAnd(items) + (result.missing().size() > SENTENCE_TYPES ? "…" : "");
                yield message("capture.completeness.text.missing", list);
            }
        };
    }

    private String missingItem(CaptureCompletenessRules.Missing missing) {
        String item = missing.count() + " " + label(missing.type(), missing.side());
        boolean previous = !missing.month().equals(YearMonth.from(LocalDateTime.now(clock)));
        return previous ? message("capture.completeness.item.previous", item, monthLabel(missing.month())) : item;
    }

    private String joinWithAnd(List<String> values) {
        if (values.size() <= 1) {
            return values.isEmpty() ? "" : values.getFirst();
        }
        return String.join(", ", values.subList(0, values.size() - 1)) + " " + message("capture.memory.and") + " " + values.getLast();
    }

    private String label(Type type, Side side) {
        return message("capture.completeness.label." + type.name() + "." + (type == Type.CTE || type == Type.NFSE ? "BOTH" : side.name()));
    }

    private CaptureCompanyDTO.Row rowDto(Row row) {
        CaptureCompletenessRules.Basis basis = row.reference();
        CaptureCompanyDTO.Reference reference = basis == null ? null
                : new CaptureCompanyDTO.Reference("SIEG", basis.total(), offset(basis.countedAt()));
        boolean informative = row.side() == Side.OTHER_ROLES;
        List<CaptureCompanyDTO.OriginCount> origins = row.bySource() == null ? null : originCounts(row.bySource());
        return new CaptureCompanyDTO.Row(row.type().name(), row.side().name(), row.month().toString(), row.windowFrom(),
                row.windowTo(), row.present(), reference, informative ? null : row.missing(),
                informative ? null : row.status().name(),
                row.reason() == null ? null : message("capture.completeness.reason." + row.reason().name()), origins,
                row.siegDelivered(), row.notice() == null ? null : notice(row.notice()), row.referenceStale(), memory(row));
    }

    private List<CaptureCompanyDTO.OriginCount> originCounts(Map<CaptureCompletenessRules.Origin, Integer> by) {
        Map<CaptureCompletenessRules.Origin, Integer> sorted = new EnumMap<>(CaptureCompletenessRules.Origin.class);
        sorted.putAll(by);
        return sorted.entrySet().stream().filter(entry -> entry.getValue() > 0)
                .map(entry -> new CaptureCompanyDTO.OriginCount(entry.getKey().name(), entry.getValue())).toList();
    }

    private String notice(CaptureCompletenessRules.Notice notice) {
        return message("capture.completeness.notice", String.valueOf(notice.reference()), String.valueOf(notice.siegDelivered()),
                String.valueOf(notice.otherOrigin()));
    }

    /** The memory of the line: the numbers, the window and the reference, so the Fiscal can conferir without the SIEG. */
    private String memory(Row row) {
        String label = label(row.type(), row.side());
        if (row.side() == Side.OTHER_ROLES) {
            return message("capture.completeness.memory.other.roles", String.valueOf(row.present()), message(
                    "capture.completeness.label.NFE.OTHER_ROLES"));
        }
        String present = row.present() == null ? "?" : String.valueOf(row.present());
        String from = row.windowFrom() == null ? "" : row.windowFrom().format(DATE);
        String to = row.windowTo() == null ? "" : row.windowTo().format(DATE);
        CaptureCompletenessRules.Basis basis = row.reference();
        if (basis == null) {
            return message("capture.completeness.memory.no.reference", present, label, from, to,
                    message("capture.completeness.reason." + row.reason().name()));
        }
        String when = basis.countedAt() == null ? "" : basis.countedAt().format(DATE_TIME);
        String text = row.side() == Side.BOTH
                ? message("capture.completeness.memory.both", present, label, from, to, String.valueOf(basis.total()),
                String.valueOf(basis.issued()), String.valueOf(basis.received()), when)
                : message("capture.completeness.memory.single", present, label, from, to, String.valueOf(basis.total()), when);
        return row.referenceStale() ? text + " " + message("capture.completeness.memory.stale",
                basis.countedAt().format(SHORT_DATE_TIME)) : text;
    }

    private String monthLabel(YearMonth month) {
        return message("capture.month." + month.getMonthValue()) + "/" + month.getYear();
    }

    /** A time kept in the JVM's zone (the notes' audit clock) as an instant shown with the offset of Recife. */
    private static OffsetDateTime jvmOffset(LocalDateTime jvm) {
        return jvm == null ? null : jvm.atZone(ZoneId.systemDefault()).withZoneSameInstant(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private static OffsetDateTime offset(LocalDateTime recife) {
        return recife == null ? null : recife.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private String message(String key, String... args) {
        return args.length == 0 ? messages.getMessage(key) : messages.getMessage(key, args);
    }

    /** The count of companies by completeness status, on the same base as the situations (the summary). */
    public static Map<String, Long> summary(List<Status> statuses) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Status status : Status.values()) {
            counts.put(status.name(), 0L);
        }
        statuses.forEach(status -> counts.merge(status.name(), 1L, Long::sum));
        return counts;
    }
}
