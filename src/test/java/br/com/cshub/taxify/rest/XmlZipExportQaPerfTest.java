package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Q-EXZ-03 / CT-EXZ-14: time to first byte, throughput, longest silence between bytes (nginx cuts at 300 s), heap and
 * Hikari connections held during the stream, on N synthetic XMLs with a storage that simulates the S3 latency.
 * Only with -Dqa.perf=true (-Dqa.n=15000 -Dqa.latency=300 -Dqa.size=10240). Local MySQL only, fictitious data.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class XmlZipExportQaPerfTest {

    static volatile long latencyMs;
    static volatile int size = 10_240;

    static class LatencyStorage extends FiscalXmlFileStorage {
        LatencyStorage(FiscalXmlSyncProperties properties, MessageService messages) {
            super(properties, messages);
        }

        @Override
        public byte[] read(String location) throws IOException {
            if (location.startsWith("syn/")) {
                try {
                    Thread.sleep(latencyMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
                byte[] content = new byte[size];
                java.util.Arrays.fill(content, (byte) ('a' + location.hashCode() % 20 + 20));
                byte[] head = ("<nfeProc>" + location + "</nfeProc>").getBytes(StandardCharsets.UTF_8);
                System.arraycopy(head, 0, content, 0, Math.min(head.length, content.length));
                return content;
            }
            return super.read(location);
        }
    }

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        LatencyStorage latencyStorage(FiscalXmlSyncProperties properties, MessageService messages) {
            return new LatencyStorage(properties, messages);
        }
    }

    @LocalServerPort
    private int port;
    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private DataSource dataSource;

    private ReformItSupport it;

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(Boolean.getBoolean("qa.perf"), "only with -Dqa.perf=true");
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, LocalDateTime.of(2026, 12, 2, 9, 0), "qaxp");
        it.assumeLocalDatabase();
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    @Test
    void measure() throws Exception {
        int n = Integer.getInteger("qa.n", 4000);
        latencyMs = Long.getLong("qa.latency", 30);
        size = Integer.getInteger("qa.size", 10_240);
        String firm = it.firm("Escritorio Perf Exemplo", "ACTIVE");
        String company = it.company(firm, "Perf Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        it.user(firm, "admin", "ADMIN", null);
        String token = it.token("admin");
        seed(company, n);

        HikariPoolMXBean pool = ((HikariDataSource) dataSource.unwrap(HikariDataSource.class)).getHikariPoolMXBean();
        System.gc();
        long heapBefore = used();
        AtomicLong peakHeap = new AtomicLong(heapBefore);
        AtomicLong maxActive = new AtomicLong();
        java.util.concurrent.atomic.AtomicBoolean streaming = new java.util.concurrent.atomic.AtomicBoolean();
        AtomicLong activeAfterHeaders = new AtomicLong(-1);
        Thread sampler = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                peakHeap.accumulateAndGet(used(), Math::max);
                if (streaming.get()) {
                    maxActive.accumulateAndGet(pool.getActiveConnections(), Math::max);
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        sampler.setDaemon(true);
        sampler.start();

        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/integrations/xmls/zip"))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("companyId", company,
                        "dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-30", "documentTypes", List.of("NFE")))))
                .build();
        long t0 = System.nanoTime();
        HttpResponse<InputStream> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
        long headersMs = (System.nanoTime() - t0) / 1_000_000;
        assertThat(response.statusCode()).isEqualTo(200);
        activeAfterHeaders.set(pool.getActiveConnections());
        streaming.set(true);
        long[] firstByte = {-1};
        long[] last = {System.nanoTime()};
        long[] maxGap = {0};
        long[] bytes = {0};
        InputStream timed = new InputStream() {
            private final InputStream in = response.body();

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int r = in.read(b, off, len);
                long now = System.nanoTime();
                if (r > 0) {
                    if (firstByte[0] < 0) {
                        firstByte[0] = (now - t0) / 1_000_000;
                    }
                    maxGap[0] = Math.max(maxGap[0], (now - last[0]) / 1_000_000);
                    last[0] = now;
                    bytes[0] += r;
                }
                return r;
            }
        };
        int entries = 0;
        List<String> sample = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(timed)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                zip.transferTo(java.io.OutputStream.nullOutputStream());
                entries++;
                if (sample.size() < 2) {
                    sample.add(entry.getName());
                }
            }
        }
        long totalMs = (System.nanoTime() - t0) / 1_000_000;
        sampler.interrupt();
        long peak = peakHeap.get();
        System.gc();
        long after = used();
        System.out.printf("QA-EXZ-PERF n=%d latency=%dms size=%dB | headers=%dms firstBodyByte=%dms total=%.1fs rate=%.0f xml/s maxSilence=%dms zip=%.1fMB"
                        + " | entries=%d | heap before=%dMB peak=%dMB (delta %dMB) after=%dMB max=%dMB | hikariActive during stream: max=%d at-headers=%d%n",
                n, latencyMs, size, headersMs, firstByte[0], totalMs / 1000.0, n * 1000.0 / totalMs, maxGap[0], bytes[0] / 1048576.0,
                entries, heapBefore >> 20, peak >> 20, (peak - heapBefore) >> 20, after >> 20, Runtime.getRuntime().maxMemory() >> 20,
                maxActive.get(), activeAfterHeaders.get());
        assertThat(entries).isEqualTo(n + 1);
    }

    private static long used() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    private void seed(String company, int n) {
        Timestamp created = Timestamp.valueOf(LocalDateTime.of(2026, 12, 2, 9, 0));
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String key = String.format("26261198765432000198550010%09d1%08d0", i, i);
            rows.add(new Object[]{UUID.randomUUID().toString(), created, company, key, "syn/" + i,
                    Timestamp.valueOf(LocalDateTime.of(2026, 11, 1 + (i % 30), i % 24, (i / 24) % 60)), String.valueOf(i + 1)});
        }
        jdbc.batchUpdate("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                + " access_key, xml_file_path, direction, company_role, status, issue_date, metadata_version, number, series,"
                + " issuer_name, issuer_document, issuer_document_type, recipient_name, recipient_document, recipient_document_type,"
                + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, ?, ?, 'OUTBOUND', 'ISSUER', 'AUTHORIZED', ?, 0, ?, '1', 'Fornecedor Ficticio',"
                + " '12345678000195', 'CNPJ', 'Comercio Ficticio', '11222333000181', 'CNPJ', 100, 12, 0, 0, 0, 0)", rows);
    }
}
