package br.com.cshub.taxify.service.xmlexport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec 2026-12-02, EXZ-RN-07 to 16 and 20: the ZIP of the exports without Spring or a database - a fake storage, the real
 * bundles of messages, the numbers of the spec's cases (CT-EXZ-05 to 09, 12, 15, 16, 18, 23, 24).
 */
class XmlZipExporterTest {

    private static final String CNPJ = "11222333000181";
    private static final String KEY_A = "26261098765432000198550010000000011000000010";
    private static final String KEY_B = "26261098765432000198550010000000021000000020";
    private static final String KEY_C = "26261098765432000198550010000000031000000030";

    private final FiscalXmlFileStorage storage = mock(FiscalXmlFileStorage.class);
    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-02T15:30:00Z"), ZoneId.of("America/Recife"));
    private MessageService messages;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        Locale.setDefault(Locale.forLanguageTag("pt-BR"));
        ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
        source.setBasenames("classpath:/i18n/fields", "classpath:/i18n/errors", "classpath:/i18n/messages");
        source.setDefaultEncoding("UTF-8");
        messages = new MessageService(source);
        when(currentUser.currentUserIdClaim()).thenReturn(Optional.of("user-1"));
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger("br.com.cshub.taxify.service.xmlexport")).addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger("br.com.cshub.taxify.service.xmlexport")).detachAppender(logs);
    }

    private XmlZipExporter exporter(int maxDocuments, int maxConcurrent) {
        XmlExportProperties properties = new XmlExportProperties();
        properties.setMaxDocuments(maxDocuments);
        properties.setMaxConcurrent(maxConcurrent);
        return new XmlZipExporter(properties, storage, currentUser, messages, clock);
    }

    private static XmlExportRow row(String type, String number, String key, String path, LocalDateTime purged) {
        return new XmlExportRow(UUID.randomUUID(), type, number, "1", LocalDateTime.of(2026, 11, Integer.parseInt(number), 10, 0),
                key, path, null, purged);
    }

    private static XmlExportSelection selection(List<XmlExportRow> rows) {
        return new XmlExportSelection(UUID.randomUUID(), UUID.randomUUID(), "Comercial Exemplo Ltda", CNPJ, "nfe",
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), List.of("Aba: Saídas", "CFOP: 5102, 6102"),
                List.of("direction", "cfops"), rows.size(), rows);
    }

    /** What the query services return when the count is within the limit. */
    private XmlExportQuery returning(XmlExportSelection selection) {
        return max -> selection;
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                entries.put(entry.getName(), in.readAllBytes());
            }
        }
        return entries;
    }

    private byte[] stream(PreparedXmlExport export) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        export.writeTo(out);
        return out.toByteArray();
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ CA-EXZ-09, CT-EXZ-05

    @Test
    void threeXmlsAndTwoPurgedGiveTheCsvAndTheHeaders() throws Exception {
        LocalDateTime purged = LocalDateTime.of(2026, 11, 20, 4, 0);
        List<XmlExportRow> rows = List.of(row("NFE", "1", KEY_A, "a.xml", null), row("NFE", "2", KEY_B, "b.xml", null),
                row("NFE", "3", KEY_C, "c.xml", null), row("NFE", "4", "99999999999999999999999999999999999999999991", "d.xml", purged),
                row("NFE", "5", null, null, purged));
        when(storage.read(anyString())).thenAnswer(call -> ("<nfe>" + call.getArgument(0) + "</nfe>").getBytes(StandardCharsets.UTF_8));

        PreparedXmlExport export = exporter(5000, 2).prepare(XmlExportScreen.NFE, returning(selection(rows)));
        assertThat(export.total()).isEqualTo(5);
        assertThat(export.withoutXml()).isEqualTo(2);
        Map<String, byte[]> zip = unzip(stream(export));

        assertThat(zip.keySet()).containsExactly(KEY_A + ".xml", KEY_B + ".xml", KEY_C + ".xml", "_sem-xml.csv", "_filtros.txt");
        assertThat(text(zip.get(KEY_B + ".xml"))).isEqualTo("<nfe>b.xml</nfe>");
        byte[] csv = zip.get("_sem-xml.csv");
        assertThat(csv).startsWith((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        List<String> lines = text(csv).substring(1).lines().toList();
        assertThat(lines).hasSize(3);
        assertThat(lines.get(0)).isEqualTo("tipo;numero;serie;emissao;chave;motivo");
        assertThat(lines.get(1)).isEqualTo("NFE;4;1;04/11/2026;99999999999999999999999999999999999999999991;EXPURGADO");
        assertThat(lines.get(2)).isEqualTo("NFE;5;1;05/11/2026;;EXPURGADO");
        assertThat(exporter(5000, 2).slotsInUse()).isZero();
    }

    // ------------------------------------------------------------------ CT-EXZ-06, CA-EXZ-10

    @Test
    void everyDocumentWithoutAFileIsA422WithTheTotals() throws Exception {
        LocalDateTime purged = LocalDateTime.of(2026, 9, 1, 4, 0);
        List<XmlExportRow> rows = List.of(row("NFE", "1", KEY_A, "a.xml", purged), row("NFE", "2", KEY_B, "b.xml", purged),
                row("CTE", "3", KEY_C, null, null), row("NFE", "4", null, "d.xml", purged));
        XmlZipExporter exporter = exporter(5000, 2);

        assertThatThrownBy(() -> exporter.prepare(XmlExportScreen.NFE, returning(selection(rows))))
                .isInstanceOfSatisfying(UnprocessableEntityException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("error.export.no.xml");
                    assertThat(e.getExtras()).containsEntry("total", 4L).containsEntry("withoutXml", 4L);
                    assertThat(e.getMessage()).contains("4 documentos");
                });
        assertThat(exporter.slotsInUse()).as("the slot is given back").isZero();
        verify(storage, never()).read(anyString());
    }

    // ------------------------------------------------------------------ CT-EXZ-07

    @Test
    void anUnreadableFileGoesToTheCsvAndTheOthersStillSail() throws Exception {
        List<XmlExportRow> rows = List.of(row("NFE", "1", KEY_A, "a.xml", null), row("NFE", "2", KEY_B, "gone.xml", null),
                row("NFE", "3", KEY_C, "c.xml", null));
        when(storage.read("a.xml")).thenReturn("<a/>".getBytes(StandardCharsets.UTF_8));
        when(storage.read("c.xml")).thenReturn("<c/>".getBytes(StandardCharsets.UTF_8));
        when(storage.read("gone.xml")).thenThrow(new NoSuchFileException("s3://bucket/segredo/gone.xml"));

        PreparedXmlExport export = exporter(5000, 2).prepare(XmlExportScreen.NFE, returning(selection(rows)));
        assertThat(export.withoutXml()).as("the unreadable one is only found while streaming").isZero();
        Map<String, byte[]> zip = unzip(stream(export));

        assertThat(zip.keySet()).containsExactly(KEY_A + ".xml", KEY_C + ".xml", "_sem-xml.csv", "_filtros.txt");
        assertThat(text(zip.get("_sem-xml.csv"))).contains("NFE;2;1;02/11/2026;" + KEY_B + ";ILEGIVEL");
        assertThat(text(zip.get("_filtros.txt"))).contains("XMLs no arquivo: 2").contains("Documentos sem XML: 1");
        List<String> warnings = logs.list.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(warnings).anyMatch(line -> line.startsWith("xml.export.unreadable documentId="));
        assertThat(String.join("\n", warnings)).doesNotContain("gone.xml").doesNotContain("segredo");
    }

    // ------------------------------------------------------------------ CT-EXZ-08, CT-EXZ-09

    @Test
    void theLimitRefusesBeforeAnyFileIsRead() throws Exception {
        XmlZipExporter exporter = exporter(3, 2);
        // the query services hand over no rows past the limit (XmlExportSupport#selection): only the total
        XmlExportQuery four = max -> new XmlExportSelection(UUID.randomUUID(), null, "Empresa", CNPJ, "nfe", null, null, List.of(),
                List.of(), 4, List.of());

        assertThatThrownBy(() -> exporter.prepare(XmlExportScreen.NFE, four)).isInstanceOfSatisfying(UnprocessableEntityException.class, e -> {
            assertThat(e.getCode()).isEqualTo("error.export.too.many");
            assertThat(e.getExtras()).containsEntry("total", 4L).containsEntry("limit", 3);
            assertThat(e.getMessage()).contains("4 documentos").contains("limite é 3");
        });
        verify(storage, never()).read(anyString());
        assertThat(exporter.slotsInUse()).isZero();
    }

    @Test
    void exactlyTheLimitIsExported() throws Exception {
        when(storage.read(anyString())).thenReturn("<x/>".getBytes(StandardCharsets.UTF_8));
        List<XmlExportRow> three = List.of(row("NFE", "1", KEY_A, "a.xml", null), row("NFE", "2", KEY_B, "b.xml", null),
                row("NFE", "3", KEY_C, "c.xml", null));

        assertThat(unzip(stream(exporter(3, 2).prepare(XmlExportScreen.NFE, returning(selection(three))))).keySet())
                .contains(KEY_A + ".xml", KEY_B + ".xml", KEY_C + ".xml");
    }

    @Test
    void theSelectionReadsTheRowsOnlyWithinTheLimit() {
        Company company = new Company(UUID.randomUUID());
        company.setName("Empresa Exemplo");
        XmlExportSupport support = new XmlExportSupport(messages);
        List<String> reads = new ArrayList<>();

        XmlExportSelection over = support.selection(company, "nfe", null, null, support.filters(), 4, 3, () -> {
            reads.add("over");
            return List.of();
        });
        XmlExportSelection empty = support.selection(company, "nfe", null, null, support.filters(), 0, 3, () -> {
            reads.add("empty");
            return List.of();
        });
        XmlExportSelection within = support.selection(company, "nfe", null, null, support.filters(), 3, 3, () -> {
            reads.add("within");
            return List.of(row("NFE", "1", KEY_A, "a", null));
        });

        assertThat(reads).containsExactly("within");
        assertThat(over.total()).isEqualTo(4);
        assertThat(empty.total()).isZero();
        assertThat(within.rows()).hasSize(1);
    }

    @Test
    void anEmptyListIsA422() {
        XmlExportQuery none = max -> new XmlExportSelection(UUID.randomUUID(), null, "Empresa", CNPJ, "nfe", null, null, List.of(),
                List.of(), 0, List.of());

        assertThatThrownBy(() -> exporter(5000, 2).prepare(XmlExportScreen.NFE, none))
                .isInstanceOfSatisfying(UnprocessableEntityException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("error.export.empty");
                    assertThat(e.getExtras()).containsEntry("total", 0L);
                });
    }

    // ------------------------------------------------------------------ CT-EXZ-12

    @Test
    void theThirdExportIsRefusedAndASlotComesBackWhenOneEndsOrIsCanceled() throws Exception {
        XmlZipExporter exporter = exporter(5000, 2);
        CountDownLatch reading = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        when(storage.read(anyString())).thenAnswer(call -> {
            reading.countDown();
            release.await(10, TimeUnit.SECONDS);
            return "<x/>".getBytes(StandardCharsets.UTF_8);
        });
        List<XmlExportRow> one = List.of(row("NFE", "1", KEY_A, "a.xml", null));
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<?> first = pool.submit(() -> stream(exporter.prepare(XmlExportScreen.NFE, returning(selection(one)))));
            Future<?> second = pool.submit(() -> stream(exporter.prepare(XmlExportScreen.NFE, returning(selection(one)))));
            assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(exporter.slotsInUse()).isEqualTo(2);

            assertThatThrownBy(() -> exporter.prepare(XmlExportScreen.NFE, returning(selection(one))))
                    .isInstanceOfSatisfying(TooManyRequestsException.class, e -> assertThat(e.getCode()).isEqualTo("error.export.busy"));

            release.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            assertThat(exporter.slotsInUse()).isZero();
            PreparedXmlExport fourth = exporter.prepare(XmlExportScreen.NFE, returning(selection(one)));
            assertThat(exporter.slotsInUse()).isEqualTo(1);
            fourth.release();
            assertThat(exporter.slotsInUse()).isZero();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aCanceledDownloadGivesTheSlotBack() throws Exception {
        when(storage.read(anyString())).thenReturn(new byte[100_000]);
        XmlZipExporter exporter = exporter(5000, 1);
        PreparedXmlExport export = exporter.prepare(XmlExportScreen.NFE, returning(selection(List.of(row("NFE", "1", KEY_A, "a.xml", null)))));
        OutputStream gone = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("Broken pipe");
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                throw new IOException("Broken pipe");
            }
        };

        assertThatThrownBy(() -> export.writeTo(gone)).isInstanceOf(IOException.class);
        assertThat(exporter.slotsInUse()).isZero();
        assertThat(logs.list).anyMatch(e -> e.getFormattedMessage().startsWith("xml.export.aborted") && e.getFormattedMessage().contains("error=IOException"));
        exporter.prepare(XmlExportScreen.NFE, returning(selection(List.of(row("NFE", "1", KEY_A, "a.xml", null))))).release();
    }

    @Test
    void zeroConcurrentExportsRefusesEveryExport() {
        assertThatThrownBy(() -> exporter(5000, 0).prepare(XmlExportScreen.NFE, returning(selection(List.of(row("NFE", "1", KEY_A, "a", null))))))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void aFailingQueryGivesTheSlotBack() {
        XmlZipExporter exporter = exporter(5000, 1);

        assertThatThrownBy(() -> exporter.prepare(XmlExportScreen.CTE, max -> {
            throw new IllegalStateException("404");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(exporter.slotsInUse()).isZero();
    }

    // ------------------------------------------------------------------ parallel reads, order and memory

    @Test
    void slowStorageReadsRunInParallelButTheZipKeepsTheOrderAndTheWindowIsBounded() throws Exception {
        int files = 400;
        java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger peak = new java.util.concurrent.atomic.AtomicInteger();
        when(storage.read(anyString())).thenAnswer(call -> {
            peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                Thread.sleep(30); // an S3 read
                return new byte[10_000];
            } finally {
                inFlight.decrementAndGet();
            }
        });
        List<XmlExportRow> rows = new ArrayList<>();
        for (int i = 0; i < files; i++) {
            rows.add(new XmlExportRow(UUID.randomUUID(), "NFE", String.valueOf(i + 1), "1", LocalDateTime.of(2026, 11, 1, 10, 0).plusMinutes(i),
                    String.format("2626109876543200019855001%09d1000000000", i), "f" + i + ".xml", null, null));
        }
        long[] used = {0};
        long[] written = {0};
        OutputStream counting = new OutputStream() {
            @Override
            public void write(int b) {
                written[0]++;
            }

            @Override
            public void write(byte[] b, int off, int len) {
                written[0] += len;
                if (written[0] % 50 < len) {
                    used[0] = Math.max(used[0], Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
                }
            }
        };
        PreparedXmlExport export = exporter(5000, 2).prepare(XmlExportScreen.NFE, returning(selection(rows)));
        System.gc();
        long before = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();

        long started = System.nanoTime();
        export.writeTo(counting);
        double seconds = (System.nanoTime() - started) / 1e9;

        System.out.printf("EXZ-THROUGHPUT files=%d seconds=%.2f filesPerSecond=%.0f peakInFlight=%d heapGrowthMb=%.1f%n", files, seconds,
                files / seconds, peak.get(), Math.max(0, used[0] - before) / 1e6);
        assertThat(seconds).as("400 reads of 30 ms in series would take 12 s").isLessThan(6);
        assertThat(peak.get()).isGreaterThan(1).isLessThanOrEqualTo(16);
    }

    @Test
    void theEntriesStayInEmissionOrderWhateverTheReadsTakeAndAFailureIsIlegivel() throws Exception {
        when(storage.read(anyString())).thenAnswer(call -> {
            String path = call.getArgument(0);
            int n = Integer.parseInt(path.replaceAll("[^0-9]", ""));
            Thread.sleep(n % 2 == 0 ? 40 : 1); // the even ones finish later
            if (n == 3) {
                throw new IOException("boom");
            }
            return ("<" + n + "/>").getBytes(StandardCharsets.UTF_8);
        });
        List<XmlExportRow> rows = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            rows.add(row("NFE", String.valueOf(i), String.format("2626109876543200019855001%09d1000000000", i), "f" + i + ".xml", null));
        }

        Map<String, byte[]> zip = unzip(stream(exporter(5000, 1).prepare(XmlExportScreen.NFE, returning(selection(rows)))));

        List<String> names = new ArrayList<>(zip.keySet());
        assertThat(names).hasSize(13); // 11 files + csv + filters
        assertThat(names.subList(0, 3)).containsExactly(String.format("2626109876543200019855001%09d1000000000.xml", 1),
                String.format("2626109876543200019855001%09d1000000000.xml", 2), String.format("2626109876543200019855001%09d1000000000.xml", 4));
        assertThat(text(zip.get("_sem-xml.csv"))).contains("NFE;3;1;03/11/2026;").contains(";ILEGIVEL");
    }

    // ------------------------------------------------------------------ CT-EXZ-15, CT-EXZ-16, CA-EXZ-17

    @Test
    void entryNamesAreTheKeyOrTheIdAndNeverACrossingPath() {
        Set<String> used = new HashSet<>();
        UUID id = UUID.randomUUID();
        XmlExportRow synthetic = new XmlExportRow(id, "NFSE", "1", null, null, "SP/3550308/123", "x", null, null);
        XmlExportRow traversal = new XmlExportRow(UUID.randomUUID(), "NFSE", "2", null, null, "../../etc/passwd", "x", null, null);
        XmlExportRow backslash = new XmlExportRow(UUID.randomUUID(), "NFSE", "3", null, null, "a\\b", "x", null, null);
        XmlExportRow tooLong = new XmlExportRow(UUID.randomUUID(), "NFSE", "4", null, null, "A".repeat(101), "x", null, null);
        XmlExportRow noKey = new XmlExportRow(UUID.randomUUID(), "NFE", "5", null, null, null, "x", null, null);
        XmlExportRow blankKey = new XmlExportRow(UUID.randomUUID(), "NFE", "6", null, null, " ", "x", null, null);

        assertThat(PreparedXmlExport.uniqueName(synthetic, used)).isEqualTo(id + ".xml");
        for (XmlExportRow row : List.of(traversal, backslash, tooLong, noKey, blankKey)) {
            String name = PreparedXmlExport.uniqueName(row, used);
            assertThat(name).isEqualTo(row.id() + ".xml").doesNotContain("/", "\\", "..");
        }
        assertThat(PreparedXmlExport.uniqueName(new XmlExportRow(UUID.randomUUID(), "NFE", "7", null, null, "A".repeat(100), "x", null, null), used))
                .isEqualTo("A".repeat(100) + ".xml");
    }

    @Test
    void aRepeatedKeyGetsASuffix() {
        Set<String> used = new HashSet<>();
        String first = PreparedXmlExport.uniqueName(row("NFE", "1", KEY_A, "a", null), used);
        String second = PreparedXmlExport.uniqueName(row("NFE", "2", KEY_A, "b", null), used);
        String third = PreparedXmlExport.uniqueName(row("NFE", "3", KEY_A, "c", null), used);

        assertThat(List.of(first, second, third)).containsExactly(KEY_A + ".xml", KEY_A + "-2.xml", KEY_A + "-3.xml");
    }

    @Test
    void theRectifiedFileIsTheOneRead() throws Exception {
        XmlExportRow rectified = new XmlExportRow(UUID.randomUUID(), "NFE", "1", "1", LocalDateTime.of(2026, 11, 1, 10, 0), KEY_A,
                "original.xml", "retificado.xml", null);
        when(storage.read("retificado.xml")).thenReturn("<retificado/>".getBytes(StandardCharsets.UTF_8));

        Map<String, byte[]> zip = unzip(stream(exporter(5000, 2).prepare(XmlExportScreen.NFE, returning(selection(List.of(rectified))))));

        assertThat(text(zip.get(KEY_A + ".xml"))).isEqualTo("<retificado/>");
        verify(storage, never()).read("original.xml");
    }

    // ------------------------------------------------------------------ CA-EXZ-18

    @Test
    void theFileNameCarriesTheTypeTheDigitsAndThePeriod() {
        XmlExportSelection full = selection(List.of());
        assertThat(XmlZipExporter.fileName(full)).isEqualTo("nfe-11222333000181-20261101-a-20261130.zip");
        assertThat(XmlZipExporter.fileName(withFile("cte", LocalDate.of(2026, 1, 1), null))).isEqualTo("cte-11222333000181-desde-20260101.zip");
        assertThat(XmlZipExporter.fileName(withFile("nfse", null, LocalDate.of(2026, 11, 30)))).isEqualTo("nfse-11222333000181-ate-20261130.zip");
        assertThat(XmlZipExporter.fileName(withFile("nfe-nfce", null, null))).isEqualTo("nfe-nfce-11222333000181-todo-periodo.zip");
    }

    private static XmlExportSelection withFile(String type, LocalDate from, LocalDate to) {
        return new XmlExportSelection(UUID.randomUUID(), null, "Empresa", CNPJ, type, from, to, List.of(), List.of(), 1, List.of());
    }

    // ------------------------------------------------------------------ CT-EXZ-23

    @Test
    void theFiltersFileListsTheScreenTheCompanyThePeriodTheFiltersTheHourInRecifeAndTheTotals() throws Exception {
        when(storage.read(anyString())).thenReturn("<x/>".getBytes(StandardCharsets.UTF_8));
        List<XmlExportRow> rows = List.of(row("NFE", "1", KEY_A, "a.xml", null), row("NFE", "2", KEY_B, null, null));

        Map<String, byte[]> zip = unzip(stream(exporter(5000, 2).prepare(XmlExportScreen.NFE, returning(selection(rows)))));
        String filters = text(zip.get("_filtros.txt"));

        assertThat(filters).contains("Notas fiscais")
                .contains("Empresa: Comercial Exemplo Ltda (11.222.333/0001-81)")
                .contains("Período de emissão: 01/11/2026 - 30/11/2026")
                .contains("Aba: Saídas").contains("CFOP: 5102, 6102")
                .contains("Exportado em: 02/12/2026 12:30") // 15:30Z = 12:30 in Recife
                .contains("Total de documentos: 2").contains("XMLs no arquivo: 1").contains("Documentos sem XML: 1");
    }

    // ------------------------------------------------------------------ CT-EXZ-24, CA-EXZ-20

    @Test
    void theLogsCarryOnlyIdsCountsAndFilterNames() throws Exception {
        when(storage.read(anyString())).thenReturn("<x/>".getBytes(StandardCharsets.UTF_8));
        List<XmlExportRow> rows = List.of(row("NFE", "1", KEY_A, "xml/caminho-secreto/a.xml", null));
        XmlExportSelection selection = selection(rows);

        stream(exporter(5000, 2).prepare(XmlExportScreen.NFE, returning(selection)));
        assertThatThrownBy(() -> exporter(5000, 0).prepare(XmlExportScreen.NFE, returning(selection))).isInstanceOf(TooManyRequestsException.class);

        String all = String.join("\n", logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(all).contains("xml.export.done screen=NFE").contains("filters=direction,cfops").contains("total=1 included=1 withoutXml=0")
                .contains("xml.export.refused screen=NFE").contains("reason=BUSY");
        assertThat(all).doesNotContain(CNPJ).doesNotContain(KEY_A).doesNotContain("caminho-secreto").doesNotContain("Comercial Exemplo")
                .doesNotContain("5102");
    }
}
