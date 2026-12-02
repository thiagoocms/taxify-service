package br.com.cshub.taxify.service.xmlexport;

import br.com.cshub.taxify.common.CsvCells;
import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.service.xmlexport.XmlExportRow.MissingReason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * An export that passed every refusal (empty, too many, no XML, busy) and holds one of the instance's slots (EXZ-RN-12):
 * {@link #writeTo} streams the ZIP, one file at a time (EXZ-RN-11), and always gives the slot back - at the end, on an
 * error and when the browser cancels the download. {@link #release} gives it back when the stream never starts.
 */
public final class PreparedXmlExport {

    private static final Logger log = LoggerFactory.getLogger(PreparedXmlExport.class);

    /** EXZ-RN-15: the only characters an entry name may carry (never a path separator or "..") and its length. */
    private static final Pattern SAFE_NAME = Pattern.compile("[0-9A-Za-z_-]{1,100}");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private final XmlExportScreen screen;
    private final XmlExportSelection selection;
    private final String fileName;
    private final long withoutXml;
    private final String userId;
    private final FiscalXmlFileStorage storage;
    private final MessageService messages;
    private final Clock clock;
    private final Runnable giveSlotBack;
    private final ExecutorService readers;
    private final int readParallelism;
    private final AtomicBoolean released = new AtomicBoolean();

    PreparedXmlExport(XmlExportScreen screen, XmlExportSelection selection, String fileName, long withoutXml, String userId,
                      FiscalXmlFileStorage storage, MessageService messages, Clock clock, Runnable giveSlotBack,
                      ExecutorService readers, int readParallelism) {
        this.readers = readers;
        this.readParallelism = Math.max(1, readParallelism);
        this.screen = screen;
        this.selection = selection;
        this.fileName = fileName;
        this.withoutXml = withoutXml;
        this.userId = userId;
        this.storage = storage;
        this.messages = messages;
        this.clock = clock;
        this.giveSlotBack = giveSlotBack;
    }

    /** EXZ-RN-14. */
    public String fileName() {
        return fileName;
    }

    /** {@code X-Export-Total}: the documents of the filter. */
    public long total() {
        return selection.total();
    }

    /** {@code X-Export-Without-Xml}: the ones known to have no file before the stream (the unreadable come later). */
    public long withoutXml() {
        return withoutXml;
    }

    public void release() {
        if (released.compareAndSet(false, true)) {
            giveSlotBack.run();
        }
    }

    /**
     * Writes the ZIP: the XMLs oldest first, then {@code _sem-xml.csv} (only when something is missing) and
     * {@code _filtros.txt}, both last so they carry the unreadable files found on the way (EXZ-RN-15).
     *
     * @throws IOException when the client is gone or the output fails (EXZ-RN-18)
     */
    public void writeTo(OutputStream out) throws IOException {
        long started = System.nanoTime();
        int written = 0;
        try {
            Map<XmlExportRow, MissingReason> missing = new LinkedHashMap<>();
            ZipOutputStream zip = new ZipOutputStream(out);
            Set<String> usedNames = new HashSet<>();
            Deque<Pending> window = new ArrayDeque<>();
            Iterator<XmlExportRow> rows = selection.rows().iterator();
            try {
                while (rows.hasNext() || !window.isEmpty()) {
                    fill(window, rows);
                    Pending head = window.poll();
                    if (head.known() != null) {
                        missing.put(head.row(), head.known());
                        continue;
                    }
                    byte[] content = await(head);
                    if (content == null) {
                        missing.put(head.row(), MissingReason.ILEGIVEL);
                        continue;
                    }
                    zip.putNextEntry(new ZipEntry(uniqueName(head.row(), usedNames)));
                    zip.write(content);
                    zip.closeEntry();
                    written++;
                    out.flush(); // bytes leave at once, entry by entry: a proxy in front sees the download alive
                }
            } finally {
                window.forEach(pending -> {
                    if (pending.future() != null) {
                        pending.future().cancel(true);
                    }
                });
            }
            if (!missing.isEmpty()) {
                putText(zip, "_sem-xml.csv", withBom(missingCsv(missing)));
            }
            putText(zip, "_filtros.txt", filtersText(written, missing.size()).getBytes(StandardCharsets.UTF_8));
            zip.finish();
            zip.flush();
            long unreadable = missing.values().stream().filter(reason -> reason == MissingReason.ILEGIVEL).count();
            log.info("xml.export.done screen={} companyId={} userId={} firmId={} filters={} total={} included={} withoutXml={} unreadable={} reads={} avgReadMs={} p95ReadMs={} ms={}",
                    screen, selection.companyId(), userId, selection.firmId(), String.join(",", selection.filterNames()),
                    selection.total(), written, withoutXml, unreadable, readMillis.size(), average(), p95(), (System.nanoTime() - started) / 1_000_000);
        } catch (IOException | RuntimeException e) {
            log.warn("xml.export.aborted screen={} companyId={} userId={} written={} error={}", screen, selection.companyId(),
                    userId, written, e.getClass().getSimpleName());
            throw e;
        } finally {
            release();
        }
    }

    /** A row in the window: the read in flight, or null when the file is known missing. */
    private record Pending(XmlExportRow row, MissingReason known, Future<byte[]> future) {
    }

    /** EXZ-RN-11: keeps at most {@code readParallelism} files in flight or waiting - the back-pressure. */
    private void fill(Deque<Pending> window, Iterator<XmlExportRow> rows) {
        while (rows.hasNext() && window.size() < readParallelism) {
            XmlExportRow row = rows.next();
            MissingReason known = row.knownMissingReason();
            window.add(new Pending(row, known, known != null ? null : readers.submit(() -> read(row))));
        }
    }

    private byte[] await(Pending pending) throws IOException {
        try {
            return pending.future().get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (ExecutionException | CancellationException e) {
            return null;
        }
    }

    private long average() {
        return (long) readMillis.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    private long p95() {
        long[] sorted = readMillis.stream().mapToLong(Long::longValue).sorted().toArray();
        return sorted.length == 0 ? 0 : sorted[(int) Math.min(sorted.length - 1, Math.ceil(sorted.length * 0.95) - 1)];
    }

    /** The file, or null when the storage could not read it (the document goes to the CSV as ILEGIVEL, EXZ-RN-07). */
    /** Milliseconds of every storage read, for the average and the p95 of the closing log. */
    private final Queue<Long> readMillis = new ConcurrentLinkedQueue<>();

    private byte[] read(XmlExportRow row) {
        long started = System.nanoTime();
        try {
            return storage.read(row.filePath());
        } catch (IOException | RuntimeException e) {
            log.warn("xml.export.unreadable documentId={}", row.id());
            return null;
        } finally {
            readMillis.add((System.nanoTime() - started) / 1_000_000);
        }
    }

    /** The access key when it is safe as a file name, else the id; a repeated name gets -2, -3... (EXZ-RN-15). */
    static String uniqueName(XmlExportRow row, Set<String> usedNames) {
        String base = row.accessKey() != null && SAFE_NAME.matcher(row.accessKey()).matches() ? row.accessKey() : String.valueOf(row.id());
        String name = base + ".xml";
        int suffix = 2;
        while (!usedNames.add(name)) {
            name = base + "-" + suffix++ + ".xml";
        }
        return name;
    }

    private static void putText(ZipOutputStream zip, String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private static byte[] withBom(String text) {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, all, 0, BOM.length);
        System.arraycopy(body, 0, all, BOM.length, body.length);
        return all;
    }

    /** tipo;numero;serie;emissao;chave;motivo - UTF-8 with BOM, ";" (EXZ-RN-15). */
    private static String missingCsv(Map<XmlExportRow, MissingReason> missing) {
        StringBuilder csv = new StringBuilder("tipo;numero;serie;emissao;chave;motivo\r\n");
        missing.forEach((row, reason) -> csv
                .append(CsvCells.cell(row.type(), ';')).append(';')
                .append(CsvCells.cell(row.number(), ';')).append(';')
                .append(CsvCells.cell(row.series(), ';')).append(';')
                .append(row.issueDate() == null ? "" : DAY.format(row.issueDate())).append(';')
                .append(CsvCells.cell(row.accessKey(), ';')).append(';')
                .append(reason).append("\r\n"));
        return csv.toString();
    }

    private String filtersText(int included, int missing) {
        List<String> lines = new ArrayList<>();
        lines.add(messages.getMessage("export.xml.screen." + screen));
        lines.add(messages.getMessage("export.xml.company") + ": " + selection.companyName() + " ("
                + DocumentNumbers.format(selection.companyDocument()) + ")");
        lines.add(messages.getMessage("export.xml.period") + ": " + FilterLines.period(messages, selection.from(), selection.to()));
        lines.addAll(selection.filterLines());
        lines.add(messages.getMessage("export.xml.exportedAt") + ": " + MOMENT.format(LocalDateTime.now(clock)));
        lines.add(messages.getMessage("export.xml.total") + ": " + selection.total());
        lines.add(messages.getMessage("export.xml.included") + ": " + included);
        lines.add(messages.getMessage("export.xml.missing") + ": " + missing);
        return String.join("\r\n", lines) + "\r\n";
    }
}
