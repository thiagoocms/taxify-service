package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.dominioexport.CfopMirrorWriter;
import br.com.cshub.taxify.domain.dominioexport.CfopMirrorWriter.GuardException;
import br.com.cshub.taxify.domain.dominioexport.CfopMirrorWriter.InconsistentException;
import br.com.cshub.taxify.domain.dominioexport.CfopMirrorWriter.ItemExpectation;
import br.com.cshub.taxify.domain.dominioexport.DominioExport;
import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Filter;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.XmlRequest;
import br.com.cshub.taxify.exception.BusinessException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.service.dominioexport.DominioXmlFiles.LeftOutNote;
import br.com.cshub.taxify.service.dominioexport.DominioXmlFiles.WrittenNote;
import br.com.cshub.taxify.service.dominioexport.XmlMirrorSelector.XmlSelection;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.MirrorItem;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.Version;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.XmlNote;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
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
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * {@code POST /dominio-exports/xml} (spec 2026-12-10, B-XES-05): the same slots and readers as the TXT, the XML of each
 * note read from the storage (the rectified file when the note has one, never the original in its place), the CFOP of
 * the rectified items swapped on the bytes ({@link CfopMirrorWriter}) and everything put in a temporary ZIP. Nothing is
 * stored and no column of the note changes (XES-RN-12). Logs carry ids, counts and times only (XES-RN-27).
 */
@Service
public class DominioXmlExportService {

    private static final Logger log = LoggerFactory.getLogger(DominioXmlExportService.class);
    private static final DateTimeFormatter COMPACT_DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final Pattern SAFE_NAME = Pattern.compile("[0-9A-Za-z_-]{1,100}");

    /** What reading and swapping one note gave: the bytes, or why the note stays out. */
    private record Built(byte[] bytes, ExclusionReason reason, String items) {
        static Built ok(byte[] bytes) {
            return new Built(bytes, null, "");
        }

        static Built failed(ExclusionReason reason, String items) {
            return new Built(null, reason, items);
        }
    }

    private final DominioExportProperties properties;
    private final DominioExportGate gate;
    private final XmlMirrorSelector selector;
    private final DominioExportHistoryService history;
    private final FiscalXmlFileStorage storage;
    private final CurrentUserService currentUser;
    private final MessageService messages;
    private final Clock clock;
    private final ExportCapacity capacity;

    public DominioXmlExportService(DominioExportProperties properties, DominioExportGate gate, XmlMirrorSelector selector,
                                   DominioExportHistoryService history, FiscalXmlFileStorage storage,
                                   CurrentUserService currentUser, MessageService messages, Clock clock, ExportCapacity capacity) {
        this.properties = properties;
        this.gate = gate;
        this.selector = selector;
        this.history = history;
        this.storage = storage;
        this.currentUser = currentUser;
        this.messages = messages;
        this.clock = clock;
        this.capacity = capacity;
    }

    public PreparedDominioExport export(XmlRequest request) {
        gate.requireXmlMirrorEnabled();
        long started = System.nanoTime();
        if (!capacity.slots().tryAcquire()) {
            String code = "error.export.busy";
            throw new TooManyRequestsException(code, messages.getMessage(code));
        }
        UUID companyId = null;
        UUID firmId = null;
        try {
            Filter filter = request.toFilter();
            XmlSelection selection = selector.select(filter);
            companyId = selection.company().getId();
            firmId = selection.firmId();
            return build(selection, filter, started);
        } catch (RuntimeException failure) {
            // a refusal of the business (404, 422, 429) is expected traffic; anything else is a failure
            if (failure instanceof BusinessException) {
                log.warn("dominio.xmlExport.failed firmId={} companyId={} error={} ms={}", firmId, companyId,
                        failure.getClass().getSimpleName(), millis(started));
            } else {
                log.error("dominio.xmlExport.failed firmId={} companyId={} error={} ms={}", firmId, companyId,
                        failure.getClass().getSimpleName(), millis(started));
            }
            throw failure;
        } finally {
            capacity.slots().release();
        }
    }

    private PreparedDominioExport build(XmlSelection selection, Filter filter, long started) {
        List<XmlNote> candidates = selection.notes().stream().filter(XmlNote::exportable).toList();
        List<LeftOutNote> leftOut = new ArrayList<>();
        List<ExclusionReason> reasons = new ArrayList<>();
        selection.notes().stream().filter(note -> !note.exportable()).forEach(note -> {
            reasons.add(note.reason());
            leftOut.add(new LeftOutNote(note.note(), note.reason().name(), itemsOf(note)));
        });
        if (selection.notes().isEmpty()) {
            String code = "error.dominioExport.empty";
            throw new UnprocessableEntityException(code, messages.getMessage(code));
        }
        if (candidates.isEmpty()) {
            throw nothingExportable(selection.notes().size(), reasons);
        }
        Map<XmlNote, byte[]> bytes = new LinkedHashMap<>();
        readAll(candidates, bytes, leftOut, reasons);
        if (bytes.isEmpty()) {
            throw nothingExportable(selection.notes().size(), reasons);
        }
        return deliver(selection, filter, bytes, leftOut, reasons, started);
    }

    private PreparedDominioExport deliver(XmlSelection selection, Filter filter, Map<XmlNote, byte[]> bytes,
                                          List<LeftOutNote> leftOut, List<ExclusionReason> reasons, long started) {
        String base = "dominio-entradas-xml-" + DocumentNumbers.onlyDigits(selection.company().getDocument().getNumber()) + "-"
                + COMPACT_DAY.format(selection.periodStart()) + "-a-" + COMPACT_DAY.format(selection.periodEnd());
        Path file = null;
        try {
            file = Files.createTempFile("dominio-xml-export-", ".zip");
            List<WrittenNote> written = new ArrayList<>();
            byte[] filesCsv;
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file), StandardCharsets.UTF_8)) {
                Map<String, Integer> names = new HashMap<>();
                for (Map.Entry<XmlNote, byte[]> entry : bytes.entrySet()) {
                    String name = entryName(entry.getKey().note(), names);
                    entry(zip, name, entry.getValue());
                    written.add(new WrittenNote(entry.getKey().note(), name, entry.getKey().version(),
                            entry.getKey().mirroredItems(), sha256(entry.getValue())));
                }
                filesCsv = DominioXmlFiles.files(written);
                entry(zip, "_arquivos.csv", filesCsv);
                entry(zip, "_memoria-cfop-espelho.csv", DominioXmlFiles.mirrorMemory(written));
                if (!leftOut.isEmpty()) {
                    entry(zip, "_fora-da-exportacao.csv", DominioXmlFiles.leftOut(leftOut));
                }
                entry(zip, "_leia-me.txt", DominioFiles.readMe(readMe(selection, filter, written, reasons)));
            }
            int mirroredItems = written.stream().mapToInt(note -> note.mirrored().size()).sum();
            int mirroredNotes = (int) written.stream().filter(note -> !note.mirrored().isEmpty()).count();
            Optional<UUID> exportId = history.record(summary(selection, filter, written.size(), mirroredNotes, mirroredItems,
                    leftOut.size(), reasons, sha256(filesCsv)));
            log.info("dominio.xmlExport.done exportId={} firmId={} companyId={} userId={} notes={} mirroredNotes={} mirroredItems={} excluded={} bytes={} ms={}",
                    exportId.orElse(null), selection.firmId(), selection.company().getId(),
                    currentUser.currentUserIdClaim().orElse(null), written.size(), mirroredNotes, mirroredItems, leftOut.size(),
                    Files.size(file), millis(started));
            return new PreparedDominioExport(file, base + ".zip", exportId.orElse(null), written.size(), mirroredItems,
                    leftOut.size(), mirroredNotes);
        } catch (IOException | RuntimeException failure) {
            deleteQuietly(file);
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("could not build the export file", failure);
        }
    }

    // ------------------------------------------------------------------ reading and swapping

    private void readAll(List<XmlNote> candidates, Map<XmlNote, byte[]> bytes, List<LeftOutNote> leftOut, List<ExclusionReason> reasons) {
        int chunk = Math.max(1, properties.getReadParallelism());
        for (int start = 0; start < candidates.size(); start += chunk) {
            List<XmlNote> slice = candidates.subList(start, Math.min(candidates.size(), start + chunk));
            List<Future<Built>> reads = new ArrayList<>();
            for (XmlNote note : slice) {
                reads.add(capacity.readers().submit(buildOf(note)));
            }
            for (int index = 0; index < slice.size(); index++) {
                XmlNote note = slice.get(index);
                Built built = join(reads.get(index));
                if (built.reason() == null) {
                    bytes.put(note, built.bytes());
                } else {
                    reasons.add(built.reason());
                    leftOut.add(new LeftOutNote(note.note(), built.reason().name(), built.items()));
                }
            }
        }
    }

    private Built join(Future<Built> read) {
        try {
            return read.get(Math.max(1, properties.getReadTimeoutSeconds()), TimeUnit.SECONDS);
        } catch (ExecutionException | InterruptedException | TimeoutException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            read.cancel(true);
            // the class only: the message of an I/O or parser error can quote a path or the XML itself
            log.info("dominio.xmlExport.unreadable error={}", failure.getCause() == null ? failure.getClass().getSimpleName()
                    : failure.getCause().getClass().getSimpleName());
            return Built.failed(ExclusionReason.XML_ILEGIVEL, "");
        }
    }

    /** XES-RN-02/03: the rectified file when there is one - a failure to read it never falls back to the original. */
    private Callable<Built> buildOf(XmlNote note) {
        return () -> {
            NoteRow row = note.note();
            if (!row.isRectified()) {
                return Built.ok(storage.read(row.xmlFilePath()));
            }
            byte[] base = storage.read(row.rectifiedFilePath());
            Map<Integer, ItemExpectation> expected = new HashMap<>();
            for (ItemRow item : note.items()) {
                if (item.itemNumber() == null) {
                    return inconsistent(row, null, "MISSING_ITEM", "");
                }
                expected.put(item.itemNumber(), new ItemExpectation(item.effectiveCfop() == null ? item.supplierCfop() : item.effectiveCfop(), null));
            }
            for (MirrorItem item : note.mirroredItems()) {
                ItemRow stored = item.item();
                expected.put(stored.itemNumber(), new ItemExpectation(stored.effectiveCfop(), item.result().mirror()));
            }
            try {
                return Built.ok(CfopMirrorWriter.write(base, expected));
            } catch (InconsistentException difference) {
                return inconsistent(row, difference.itemNumber(), difference.kind().name(), itemText(note, difference.itemNumber()));
            } catch (GuardException guard) {
                log.error("dominio.xmlExport.guard documentId={} itemNumber={}", row.id(), guard.itemNumber());
                return Built.failed(ExclusionReason.RETIFICADA_INCONSISTENTE, itemText(note, guard.itemNumber()));
            }
        };
    }

    private Built inconsistent(NoteRow row, Integer itemNumber, String kind, String items) {
        log.warn("dominio.xmlExport.inconsistent documentId={} itemNumber={} kind={}", row.id(), itemNumber, kind);
        return Built.failed(ExclusionReason.RETIFICADA_INCONSISTENTE, items);
    }

    private static String itemText(XmlNote note, Integer itemNumber) {
        return itemNumber == null ? "" : itemNumber + ":" + note.items().stream().filter(item -> itemNumber.equals(item.itemNumber()))
                .map(item -> item.effectiveCfop() == null ? "" : item.effectiveCfop()).findFirst().orElse("");
    }

    /** {@code nItem:CFOP} of the items that left the note out (XES-RN-19). */
    private static String itemsOf(XmlNote note) {
        ExclusionReason reason = note.reason();
        if (reason != ExclusionReason.CFOP_RETIFICADO_SAIDA && reason != ExclusionReason.CFOP_RETIFICADO_INVALIDO) {
            return "";
        }
        return note.mirrorItems().stream().filter(item -> item.status().equals(reason.name()))
                .map(item -> item.item().itemNumber() + ":" + item.rectifiedCfop()).collect(Collectors.joining(","));
    }

    // ------------------------------------------------------------------ the ZIP, the read-me and the history

    private static String entryName(NoteRow note, Map<String, Integer> used) {
        String key = note.accessKey() != null && SAFE_NAME.matcher(note.accessKey()).matches() ? note.accessKey() : note.id().toString();
        int count = used.merge(key, 1, Integer::sum);
        return (count == 1 ? key : key + "-" + count) + ".xml";
    }

    private static void entry(ZipOutputStream zip, String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private List<String> readMe(XmlSelection selection, Filter filter, List<WrittenNote> written, List<ExclusionReason> reasons) {
        long original = written.stream().filter(note -> note.version() == Version.ORIGINAL).count();
        long rectified = written.stream().filter(note -> note.version() == Version.RETIFICADA).count();
        long mirrored = written.stream().filter(note -> note.version() == Version.RETIFICADA_COM_ESPELHO).count();
        long items = written.stream().mapToLong(note -> note.mirrored().size()).sum();
        String reasonText = XmlPreviewBuilder.excludedOf(reasons).stream().map(line -> line.reason() + "=" + line.notes())
                .collect(Collectors.joining(", "));
        List<String> filters = new ArrayList<>(selection.filterNames());
        if (filter.includesDivergent()) {
            filters.add("includeDivergent");
        }
        return List.of(messages.getMessage("dominioXml.readme.title"),
                messages.getMessage("dominioExport.readme.company", selection.company().getName()),
                messages.getMessage("dominioExport.readme.period", DAY.format(selection.periodStart()), DAY.format(selection.periodEnd())),
                messages.getMessage("dominioExport.readme.filters", filters.isEmpty() ? "-" : String.join(", ", filters)),
                messages.getMessage("dominioExport.readme.generatedAt", MOMENT.format(LocalDateTime.now(clock))),
                messages.getMessage("dominioXml.readme.totals", String.valueOf(written.size()), String.valueOf(original),
                        String.valueOf(rectified), String.valueOf(mirrored), String.valueOf(items), String.valueOf(reasons.size())),
                messages.getMessage("dominioXml.readme.excluded", reasonText.isEmpty() ? "-" : reasonText),
                "",
                messages.getMessage("dominioXml.readme.warning"));
    }

    private DominioExport.Summary summary(XmlSelection selection, Filter filter, int notes, int mirroredNotes, int mirroredItems,
                                          int excluded, List<ExclusionReason> reasons, String sha) {
        Optional<User> user = currentUser.getCurrentUser();
        Map<String, Long> counts = new LinkedHashMap<>();
        XmlPreviewBuilder.excludedOf(reasons).forEach(line -> counts.put(line.reason(), line.notes()));
        return new DominioExport.Summary(selection.firmId(), selection.company().getId(),
                user.map(found -> found.getId().toString()).orElse(null), user.map(User::getName).orElse(null),
                LocalDateTime.now(clock.withZone(ZoneOffset.UTC)), selection.periodStart(), selection.periodEnd(),
                String.join(",", selection.filterNames()), notes, mirroredItems, excluded, json(counts), filter.includesDivergent(),
                sha, DominioExport.FORMAT_XML_MIRROR, mirroredNotes, mirroredItems);
    }

    private static String json(Map<String, Long> counts) {
        StringBuilder out = new StringBuilder("{");
        counts.forEach((reason, total) -> out.append(out.length() > 1 ? "," : "").append('"').append(reason).append("\":").append(total));
        return out.append('}').toString();
    }

    private UnprocessableEntityException nothingExportable(int total, List<ExclusionReason> reasons) {
        String code = "error.dominioExport.nothing.exportable";
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("total", total);
        Map<String, Long> counts = new LinkedHashMap<>();
        XmlPreviewBuilder.excludedOf(reasons).forEach(line -> counts.put(line.reason(), line.notes()));
        extras.put("excludedByReason", counts);
        return new UnprocessableEntityException(code, messages.getMessage(code, String.valueOf(total)), extras);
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
