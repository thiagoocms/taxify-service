package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.dominioexport.AccumulatorTable;
import br.com.cshub.taxify.domain.dominioexport.DominioExport;
import br.com.cshub.taxify.domain.dominioexport.DominioTxtWriter;
import br.com.cshub.taxify.domain.dominioexport.DominioTxtWriter.CfopGuardException;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.BlockMemory;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.Grouping;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.ResolvedItem;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.XmlItem;
import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Filter;
import br.com.cshub.taxify.exception.ServiceUnavailableException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.service.dominioexport.DominioFiles.ExportedNote;
import br.com.cshub.taxify.service.dominioexport.DominioExportSelector.Selection;
import br.com.cshub.taxify.service.dominioexport.DominioXmlReader.NfeValues;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedItem;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedNote;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * {@code POST /dominio-exports} (spec 2026-12-07, B-DOM-05/06): takes one of the instance's slots (a third export is a
 * 429), selects the notes as the preview does, reads the <b>original</b> XMLs 16 at a time (DOM-RN-13, 24), builds the
 * {@code 1000} blocks, writes the TXT and the ZIP in a temporary file and records the history with the TXT's SHA-256.
 * The XML is never altered and nothing is stored. Logs carry ids, counts and times only (DOM-RN-27).
 */
@Service
public class DominioExportService {

    private static final Logger log = LoggerFactory.getLogger(DominioExportService.class);
    private static final DateTimeFormatter COMPACT_DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final DominioExportProperties properties;
    private final DominioExportGate gate;
    private final DominioExportSelector selector;
    private final DominioExportHistoryService history;
    private final FiscalXmlFileStorage storage;
    private final CurrentUserService currentUser;
    private final MessageService messages;
    private final Clock clock;
    private final ExportSlots slots;
    private final ExecutorService readers;

    public DominioExportService(DominioExportProperties properties, DominioExportGate gate, DominioExportSelector selector,
                                DominioExportHistoryService history, FiscalXmlFileStorage storage,
                                CurrentUserService currentUser, MessageService messages, Clock clock) {
        this.properties = properties;
        this.gate = gate;
        this.selector = selector;
        this.history = history;
        this.storage = storage;
        this.currentUser = currentUser;
        this.messages = messages;
        this.clock = clock;
        this.slots = new ExportSlots(properties.getMaxConcurrent());
        this.readers = Executors.newFixedThreadPool(Math.max(1, properties.getReadParallelism()) * Math.max(1, properties.getMaxConcurrent()),
                runnable -> {
                    Thread thread = new Thread(runnable, "dominio-export-reader");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    @PreDestroy
    void shutdown() {
        readers.shutdownNow();
    }

    public int slotsInUse() {
        return slots.inUse();
    }

    public PreparedDominioExport export(Filter filter) {
        gate.requireEnabled();
        long started = System.nanoTime();
        if (!slots.tryAcquire()) {
            String code = "error.export.busy";
            throw new TooManyRequestsException(code, messages.getMessage(code));
        }
        UUID companyId = null;
        UUID firmId = null;
        try {
            Charset charset = requireLayout();
            Selection selection = selector.select(filter);
            companyId = selection.company().getId();
            firmId = selection.firmId();
            return build(selection, filter, charset, started);
        } catch (RuntimeException failure) {
            log.warn("dominio.export.failed firmId={} companyId={} error={} ms={}", firmId, companyId, failure.getClass().getSimpleName(), millis(started));
            throw failure;
        } finally {
            slots.release();
        }
    }

    private PreparedDominioExport build(Selection selection, Filter filter, Charset charset, long started) {
        List<EvaluatedNote> leftOut = new ArrayList<>(selection.notes().stream().filter(note -> !note.exportable()).toList());
        List<EvaluatedNote> candidates = selection.notes().stream().filter(EvaluatedNote::exportable).toList();
        refuseWhenNothingToExport(selection, candidates, leftOut);

        List<ExportedNote> exported = new ArrayList<>();
        List<DominioTxtWriter.Note> txtNotes = new ArrayList<>();
        readAll(candidates, selection.accumulators(), exported, txtNotes, leftOut);
        if (exported.isEmpty()) {
            throw nothingExportable(selection.notes().size(), leftOut);
        }
        requireCodesOf(txtNotes);

        DominioTxtWriter.Result txt;
        try {
            txt = DominioTxtWriter.write(selection.companyDocument(), txtNotes, layoutOf(charset));
        } catch (CfopGuardException guard) {
            log.error("dominio.export.cfopGuard documentId={}", guard.documentId());
            throw guard;
        }
        return deliver(selection, filter, exported, leftOut, txt, started);
    }

    private PreparedDominioExport deliver(Selection selection, Filter filter, List<ExportedNote> exported,
                                          List<EvaluatedNote> leftOut, DominioTxtWriter.Result txt, long started) {
        int items = exported.stream().mapToInt(note -> note.evaluated().items().size()).sum();
        String base = "dominio-entradas-" + DocumentNumbers.onlyDigits(selection.companyDocument()) + "-"
                + COMPACT_DAY.format(selection.periodStart()) + "-a-" + COMPACT_DAY.format(selection.periodEnd());
        Path file = null;
        try {
            file = Files.createTempFile("dominio-export-", ".zip");
            writeZip(file, base, selection, filter, exported, leftOut, txt, items);
            Map<String, Long> reasons = PreviewBuilder.excludedCounts(leftOut);
            Optional<UUID> exportId = history.record(summary(selection, filter, exported.size(), items, leftOut.size(), reasons,
                    sha256(txt.content())));
            log.info("dominio.export.done exportId={} companyId={} userId={} notes={} items={} excluded={} bytes={} ms={}",
                    exportId.orElse(null), selection.company().getId(), currentUser.currentUserIdClaim().orElse(null),
                    exported.size(), items, leftOut.size(), Files.size(file), millis(started));
            return new PreparedDominioExport(file, base + ".zip", exportId.orElse(null), exported.size(), items, leftOut.size());
        } catch (IOException | RuntimeException failure) {
            deleteQuietly(file);
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("could not build the export file", failure);
        }
    }

    // ------------------------------------------------------------------ reading the original XMLs

    private void readAll(List<EvaluatedNote> candidates, AccumulatorTable accumulators, List<ExportedNote> exported,
                         List<DominioTxtWriter.Note> txtNotes, List<EvaluatedNote> leftOut) {
        int chunk = Math.max(1, properties.getReadParallelism());
        for (int start = 0; start < candidates.size(); start += chunk) {
            List<EvaluatedNote> slice = candidates.subList(start, Math.min(candidates.size(), start + chunk));
            List<Future<NfeValues>> reads = new ArrayList<>();
            for (EvaluatedNote note : slice) {
                reads.add(readers.submit(readOf(note)));
            }
            for (int index = 0; index < slice.size(); index++) {
                EvaluatedNote note = slice.get(index);
                Optional<ExportedNote> built = joinAndBuild(note, reads.get(index), accumulators, txtNotes);
                if (built.isPresent()) {
                    exported.add(built.get());
                } else {
                    leftOut.add(new EvaluatedNote(note.note(), ExclusionReason.XML_ILEGIVEL, note.items(), note.cfops()));
                }
            }
        }
    }

    /** The original file of the note ({@code xml_file_path}) - never the rectified one (DOM-RN-09). */
    private Callable<NfeValues> readOf(EvaluatedNote note) {
        return () -> DominioXmlReader.read(storage.read(note.note().xmlFilePath()));
    }

    private Optional<ExportedNote> joinAndBuild(EvaluatedNote note, Future<NfeValues> read, AccumulatorTable accumulators,
                                                List<DominioTxtWriter.Note> txtNotes) {
        NfeValues values;
        try {
            values = read.get(Math.max(1, properties.getReadTimeoutSeconds()), TimeUnit.SECONDS);
        } catch (ExecutionException | InterruptedException | TimeoutException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            read.cancel(true);
            // the class only: the message of an I/O or parser error can quote a path or the XML itself
            log.info("dominio.export.xml.unreadable error={}", failure.getCause() == null ? failure.getClass().getSimpleName()
                    : failure.getCause().getClass().getSimpleName());
            return Optional.empty();
        }
        List<ResolvedItem> resolved = new ArrayList<>();
        for (EvaluatedItem entry : note.items()) {
            XmlItem xml = entry.item().itemNumber() == null ? null : values.items().get(entry.item().itemNumber());
            if (xml == null) {
                log.info("dominio.export.xml.itemMismatch");
                return Optional.empty();
            }
            resolved.add(new ResolvedItem(entry.item().itemNumber(), entry.resolution(), xml));
        }
        Grouping grouping = EntryBlocks.group(resolved, values.totals(),
                cfop -> accumulators.find(cfop).map(AccumulatorTable.Accumulator::code).orElse(null));
        NoteRow row = note.note();
        txtNotes.add(new DominioTxtWriter.Note(row.id(), row.supplierDocument(), values.supplierStateRegistration(), row.number(),
                row.series(), row.issueDate().toLocalDate(), row.accessKey(), grouping.blocks()));
        return Optional.of(new ExportedNote(note, grouping));
    }

    // ------------------------------------------------------------------ refusals and layout

    private void refuseWhenNothingToExport(Selection selection, List<EvaluatedNote> candidates, List<EvaluatedNote> leftOut) {
        if (selection.notes().isEmpty()) {
            String code = "error.dominioExport.empty";
            throw new UnprocessableEntityException(code, messages.getMessage(code));
        }
        if (candidates.isEmpty()) {
            throw nothingExportable(selection.notes().size(), leftOut);
        }
    }

    private UnprocessableEntityException nothingExportable(int total, List<EvaluatedNote> notes) {
        String code = "error.dominioExport.nothing.exportable";
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("total", total);
        extras.put("excludedByReason", PreviewBuilder.excludedCounts(notes));
        return new UnprocessableEntityException(code, messages.getMessage(code, String.valueOf(total)), extras);
    }

    /** DOM-RN-21 and the section 7 of the spec: a required code left empty is a 503 - the preview does not need it. */
    private Charset requireLayout() {
        DominioExportProperties.Layout layout = properties.getLayout();
        if (blank(layout.getSpeciesCodeNfe()) || blank(layout.getSituationCodeRegular()) || blank(layout.getTaxCodeIcms())) {
            throw notConfigured();
        }
        try {
            return Charset.forName(properties.getCharset());
        } catch (IllegalArgumentException unknown) {
            throw notConfigured();
        }
    }

    /** The IPI and ST codes are needed only when a block carries IPI or ST. */
    private void requireCodesOf(List<DominioTxtWriter.Note> notes) {
        DominioExportProperties.Layout layout = properties.getLayout();
        boolean ipi = notes.stream().flatMap(note -> note.blocks().stream()).anyMatch(block -> block.amounts().ipi().signum() > 0);
        boolean st = notes.stream().flatMap(note -> note.blocks().stream()).anyMatch(block -> block.amounts().icmsSt().signum() > 0);
        if ((ipi && blank(layout.getTaxCodeIpi())) || (st && blank(layout.getTaxCodeIcmsSt()))) {
            throw notConfigured();
        }
    }

    private ServiceUnavailableException notConfigured() {
        String code = "error.dominioExport.layout.notConfigured";
        return new ServiceUnavailableException(code, messages.getMessage(code));
    }

    private DominioTxtWriter.Layout layoutOf(Charset charset) {
        DominioExportProperties.Layout layout = properties.getLayout();
        return new DominioTxtWriter.Layout(layout.getSpeciesCodeNfe(), layout.getSituationCodeRegular(), layout.getTaxCodeIcms(),
                layout.getTaxCodeIpi(), layout.getTaxCodeIcmsSt(), layout.isLineLeadingPipe(), layout.isFillDocumentCfopField57(),
                charset);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    // ------------------------------------------------------------------ the ZIP and the history

    private void writeZip(Path file, String base, Selection selection, Filter filter, List<ExportedNote> exported,
                          List<EvaluatedNote> leftOut, DominioTxtWriter.Result txt, int items) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file), StandardCharsets.UTF_8)) {
            entry(zip, base + ".txt", txt.content());
            entry(zip, "_memoria-cfop.csv", DominioFiles.cfopMemory(exported, selection.accumulators()));
            entry(zip, "_memoria-valor-contabil.csv", DominioFiles.accountingValueMemory(exported));
            entry(zip, "_fora-da-exportacao.csv", DominioFiles.leftOut(leftOut));
            entry(zip, "_leia-me.txt", DominioFiles.readMe(readMe(selection, filter, exported, leftOut, txt, items)));
        }
    }

    private static void entry(ZipOutputStream zip, String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private List<String> readMe(Selection selection, Filter filter, List<ExportedNote> exported, List<EvaluatedNote> leftOut,
                                DominioTxtWriter.Result txt, int items) {
        long differences = exported.stream().flatMap(note -> note.grouping().memories().stream())
                .map(BlockMemory::warning).filter(java.util.Objects::nonNull).count();
        return List.of(messages.getMessage("dominioExport.readme.title"),
                messages.getMessage("dominioExport.readme.company", selection.companyName()),
                messages.getMessage("dominioExport.readme.period", dayText(selection.periodStart()), dayText(selection.periodEnd())),
                messages.getMessage("dominioExport.readme.filters", filtersText(selection, filter)),
                messages.getMessage("dominioExport.readme.generatedAt", MOMENT.format(LocalDateTime.now(clock))),
                messages.getMessage("dominioExport.readme.totals", String.valueOf(exported.size()), String.valueOf(items),
                        String.valueOf(leftOut.size())),
                messages.getMessage("dominioExport.readme.warnings", String.valueOf(txt.adjustedTexts()), String.valueOf(differences)),
                "",
                messages.getMessage("dominioExport.readme.import"));
    }

    private static String dayText(java.time.LocalDate day) {
        return day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
    }

    private static String filtersText(Selection selection, Filter filter) {
        List<String> parts = new ArrayList<>(selection.filterNames());
        if (filter.includesDivergent()) {
            parts.add("includeDivergent");
        }
        return parts.isEmpty() ? "-" : String.join(", ", parts);
    }

    private DominioExport.Summary summary(Selection selection, Filter filter, int notes, int items, int excluded,
                                          Map<String, Long> reasons, String sha) {
        Optional<User> user = currentUser.getCurrentUser();
        List<String> names = new ArrayList<>(selection.filterNames());
        return new DominioExport.Summary(selection.firmId(), selection.company().getId(),
                user.map(found -> found.getId().toString()).orElse(null), user.map(User::getName).orElse(null),
                LocalDateTime.now(clock.withZone(ZoneOffset.UTC)), selection.periodStart(), selection.periodEnd(),
                String.join(",", names), notes, items, excluded, json(reasons), filter.includesDivergent(), sha);
    }

    private static String json(Map<String, Long> counts) {
        StringBuilder out = new StringBuilder("{");
        counts.forEach((reason, total) -> out.append(out.length() > 1 ? "," : "").append('"').append(reason).append("\":").append(total));
        return out.append('}').toString();
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is part of every JVM", impossible);
        }
    }

    private static void deleteQuietly(Path file) {
        if (file != null) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // the temp directory is cleaned by the system
            }
        }
    }

    private static long millis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}
