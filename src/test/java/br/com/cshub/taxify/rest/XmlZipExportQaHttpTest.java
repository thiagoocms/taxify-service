package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.service.xmlexport.XmlZipExporter;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA of the XML ZIP export (spec 2026-12-02) over REAL HTTP (random port, java.net.http): the ZIP against the list of each
 * screen on a randomised fictitious data set (oracle = the list's own answer + SQL), the refusals (401/404/422/429/400), the
 * FISCAL portfolio, the slot given back when the client aborts, and the sensitive-data check on the log (CT-EXZ-24).
 * Local MySQL only. Fictitious data, removed at the end.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.xml-export.max-documents=40", "taxify.xml-export.max-concurrent=2"})
class XmlZipExportQaHttpTest {

    private static final String URL = "http://localhost:%d/taxify-service/api/v1";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 9, 0);
    private static final Pattern DIGITS44 = Pattern.compile("\\d{44}");

    /** Storage that can be slowed, held on a latch and counted; files with a "syn/" path are generated, not stored. */
    static class QaStorage extends FiscalXmlFileStorage {
        static volatile CountDownLatch gate;
        static volatile long latencyMs;
        static final AtomicInteger READS = new AtomicInteger();

        QaStorage(FiscalXmlSyncProperties properties, MessageService messages) {
            super(properties, messages);
        }

        @Override
        public byte[] read(String location) throws IOException {
            READS.incrementAndGet();
            CountDownLatch g = gate;
            if (g != null) {
                try {
                    g.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
            if (latencyMs > 0) {
                try {
                    Thread.sleep(latencyMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
            if (location.startsWith("syn/")) {
                return ("<nfeProc>" + location + "</nfeProc>").getBytes(StandardCharsets.UTF_8);
            }
            return super.read(location);
        }
    }

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        QaStorage qaStorage(FiscalXmlSyncProperties properties, MessageService messages) {
            return new QaStorage(properties, messages);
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
    private XmlZipExporter exporter;

    private final HttpClient http = HttpClient.newHttpClient();
    private ReformItSupport it;
    private String cnpjA;
    private String a;
    private String a2;
    private String big;
    private String b;
    private String admin;
    private String fiscal;
    private String adminB;
    private int serial;
    private ListAppender<ILoggingEvent> logs;
    private final Set<String> sensitive = new LinkedHashSet<>();

    @BeforeEach
    void setUp() throws Exception {
        QaStorage.gate = null;
        QaStorage.latencyMs = 0;
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "qaxz");
        it.assumeLocalDatabase();
        String e1 = it.firm("Escritorio QA Exemplo", "ACTIVE");
        cnpjA = ReformItSupport.randomCnpj();
        String cnpjA2 = ReformItSupport.randomCnpj();
        String cnpjBig = ReformItSupport.randomCnpj();
        String cnpjB = ReformItSupport.randomCnpj();
        a = it.company(e1, "Comercial QA Exemplo Ltda", cnpjA, null);
        a2 = it.company(e1, "Outra QA Exemplo Ltda", cnpjA2, null);
        big = it.company(e1, "Grande QA Exemplo Ltda", cnpjBig, null);
        String e2 = it.firm("Escritorio QA Dois", "ACTIVE");
        b = it.company(e2, "Empresa QA Dois Ltda", cnpjB, null);
        sensitive.addAll(List.of(cnpjA, cnpjA2, cnpjBig, cnpjB, "Comercial QA Exemplo", "Outra QA Exemplo", "Grande QA Exemplo"));
        it.user(e1, "admin", "ADMIN", null);
        String f = it.user(e1, "fiscal", "EMPLOYEE", "FISCAL");
        it.portfolio(f, a);
        it.user(e2, "admin2", "ADMIN", null);
        admin = it.token("admin");
        fiscal = it.token("fiscal");
        adminB = it.token("admin2");
    }

    @AfterEach
    void tearDown() {
        QaStorage.gate = null;
        QaStorage.latencyMs = 0;
        if (logs != null) {
            ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
            List<String> offenders = new ArrayList<>();
            for (ILoggingEvent event : logs.list) {
                String message = event.getFormattedMessage();
                if (!message.contains("xml.export")) {
                    continue;
                }
                for (String s : sensitive) {
                    if (message.contains(s)) {
                        offenders.add(s + " in: " + message);
                    }
                }
                if (DIGITS44.matcher(message).find() || message.contains("syn/") || message.contains("target/") || message.contains(".xml")
                        || message.contains("@exemplo.test")) {
                    offenders.add("44-digit key / path / e-mail in: " + message);
                }
            }
            assertThat(offenders).as("sensitive data in the xml.export logs").isEmpty();
        }
        if (it != null) {
            it.removeAll();
        }
    }

    // ============================================================================ ZIP == list (randomised oracle)

    @Test
    void zipEqualsTheListForEveryFilterOfTheThreeScreens() throws Exception {
        seedRandomCompany();
        int checked = 0;
        List<List<String>> typeSets = List.of(List.of("NFE"), List.of("NFCE"), List.of("NFE", "NFCE"));
        List<String> directions = new ArrayList<>();
        directions.add(null);
        directions.add("INBOUND");
        directions.add("OUTBOUND");
        List<Map<String, Object>> extras = new ArrayList<>();
        extras.add(Map.of());
        extras.add(Map.of("cfops", List.of("5102", "6102")));
        extras.add(Map.of("reviewStatus", "DIVERGENT"));
        extras.add(Map.of("divergencia", true));
        extras.add(Map.of("origem", "SIEG"));
        extras.add(Map.of("origem", "UPLOAD", "cfops", List.of("1102")));
        extras.add(Map.of("numero", "7"));
        extras.add(Map.of("participant", "Fornecedor"));
        extras.add(Map.of("cfops", List.of("5102"), "reviewStatus", "PENDING", "participant", "Fornecedor"));
        for (List<String> types : typeSets) {
            for (String direction : directions) {
                for (Map<String, Object> extra : extras) {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("companyId", a);
                    body.put("dataEmissaoInicio", "2026-11-01");
                    body.put("dataEmissaoFim", "2026-11-30");
                    body.put("documentTypes", types);
                    if (direction != null) {
                        body.put("direction", direction);
                    }
                    body.putAll(extra);
                    Map<String, Object> listBody = new LinkedHashMap<>(body);
                    listBody.put("pagination", Map.of("page", 0, "size", 200));
                    JsonNode list = postJson("/integrations/xmls", listBody, admin).json;
                    compare("NFE " + body, list, post("/integrations/xmls/zip", body, admin),
                            types.size() == 2 ? "nfe-nfce" : types.get(0).toLowerCase());
                    checked++;
                }
            }
        }
        for (String roles : new String[]{null, "TAKER", "ISSUER", "TAKER,ISSUER"}) {
            for (String status : new String[]{null, "AUTHORIZED", "CANCELED"}) {
                for (String source : new String[]{null, "SIEG", "UPLOAD", "SEFAZ_DFE"}) {
                    StringBuilder q = new StringBuilder("?companyId=" + a + "&issuedFrom=2026-11-01&issuedTo=2026-11-30");
                    if (roles != null) {
                        for (String r : roles.split(",")) {
                            q.append("&roles=").append(r);
                        }
                    }
                    if (status != null) {
                        q.append("&status=").append(status);
                    }
                    if (source != null) {
                        q.append("&source=").append(source);
                    }
                    JsonNode list = get("/transport-documents" + q + "&page=0&size=200", admin).json;
                    compare("CTE " + q, list, get("/transport-documents/zip" + q + "&page=5&size=1&sort=x", admin), "cte");
                    checked++;
                }
            }
        }
        for (String direction : new String[]{null, "PRESTADA", "TOMADA"}) {
            for (Boolean retention : new Boolean[]{null, true}) {
                for (String fonte : new String[]{null, "SO_SIEG"}) {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("companyId", a);
                    body.put("dataEmissaoInicio", "2026-11-01");
                    body.put("dataEmissaoFim", "2026-11-30");
                    if (direction != null) {
                        body.put("direction", direction);
                    }
                    if (retention != null) {
                        body.put("somenteComRetencao", retention);
                    }
                    if (fonte != null) {
                        body.put("fonte", fonte);
                    }
                    Map<String, Object> listBody = new LinkedHashMap<>(body);
                    listBody.put("page", 0);
                    listBody.put("size", 200);
                    JsonNode list = postJson("/notas-servico/buscar", listBody, admin).json;
                    compare("NFSE " + body, list, post("/notas-servico/zip", body, admin), "nfse");
                    checked++;
                }
            }
        }
        System.out.println("QA-EXZ combos compared ZIP x list: " + checked);
        assertThat(checked).isGreaterThan(100);
    }

    /** ZIP of one answer against the list's ids: entries, CSV lines, headers, name of the file, order. */
    private void compare(String label, JsonNode list, Resp zip, String prefix) throws Exception {
        List<String> ids = new ArrayList<>();
        JsonNode content = list.get("content");
        content.forEach(n -> ids.add(n.get("id").asText()));
        long listTotal = ids.size();
        long declared = list.has("totalElements") ? list.get("totalElements").asLong() : list.get("page").get("totalElements").asLong();
        if (listTotal == 0) {
            assertThat(zip.status).as(label).isEqualTo(422);
            assertThat(zip.json.get("code").asText()).as(label).isEqualTo("error.export.empty");
            return;
        }
        assertThat(declared).as(label + " list total").isEqualTo(listTotal);
        Set<String> expectedXml = new LinkedHashSet<>();
        List<String> expectedMissingKeys = new ArrayList<>();
        List<LocalDateTime> order = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> row = jdbc.queryForMap("SELECT access_key, xml_file_path, xml_purged_at, issue_date, deleted FROM fiscal_documents WHERE id = ?", id);
            assertThat(row.get("deleted")).as(label + " deleted doc in the list").isIn(false, 0, Boolean.FALSE);
            String key = (String) row.get("access_key");
            String path = (String) row.get("xml_file_path");
            if (path == null || row.get("xml_purged_at") != null) {
                expectedMissingKeys.add(key == null ? "" : key);
            } else {
                expectedXml.add((key != null && key.matches("[0-9A-Za-z_-]{1,100}") ? key : id) + ".xml");
            }
        }
        if (expectedXml.isEmpty()) {
            assertThat(zip.status).as(label).isEqualTo(422);
            assertThat(zip.json.get("code").asText()).isEqualTo("error.export.no.xml");
            assertThat(zip.json.get("total").asLong()).isEqualTo(listTotal);
            return;
        }
        assertThat(zip.status).as(label + " " + new String(zip.body, StandardCharsets.UTF_8)).isEqualTo(200);
        assertThat(zip.header("content-type")).isEqualTo("application/zip");
        assertThat(zip.header("cache-control")).isEqualTo("no-store");
        assertThat(zip.header("x-export-total")).as(label).isEqualTo(String.valueOf(listTotal));
        assertThat(zip.header("x-export-without-xml")).as(label).isEqualTo(String.valueOf(expectedMissingKeys.size()));
        assertThat(zip.header("content-disposition")).startsWith("attachment; filename=\"" + prefix + "-").endsWith("-20261101-a-20261130.zip\"");
        Map<String, String> entries = unzip(zip.body);
        Set<String> xmlNames = new LinkedHashSet<>();
        entries.keySet().stream().filter(n -> n.endsWith(".xml")).forEach(xmlNames::add);
        assertThat(xmlNames).as(label + " entries").isEqualTo(expectedXml);
        entries.keySet().forEach(n -> assertThat(n).doesNotContain("/").doesNotContain("\\").doesNotContain(".."));
        assertThat(entries).containsKey("_filtros.txt");
        long csvLines = entries.containsKey("_sem-xml.csv")
                ? entries.get("_sem-xml.csv").lines().skip(1).filter(l -> !l.isBlank()).count() : 0;
        assertThat(csvLines).as(label + " csv lines").isEqualTo(expectedMissingKeys.size());
        assertThat(xmlNames.size() + csvLines).as(label + " CA-EXZ-01 included + csv = total").isEqualTo(listTotal);
        if (csvLines > 0) {
            assertThat(entries.get("_sem-xml.csv")).startsWith("﻿tipo;numero;serie;emissao;chave;motivo");
        }
        assertThat(entries.get("_filtros.txt")).contains("Total de documentos: " + listTotal);
        // the entries come in ascending issue date: the order of the entries equals the DB order by issue_date,id
        List<String> orderedNames = new ArrayList<>(xmlNames);
        List<String> dbOrder = new ArrayList<>();
        jdbc.queryForList("SELECT id, access_key FROM fiscal_documents WHERE id IN (" + "?,".repeat(ids.size()).replaceAll(",$", "")
                + ") ORDER BY issue_date, id", ids.toArray()).forEach(r -> {
            String key = (String) r.get("access_key");
            String name = (key != null && key.matches("[0-9A-Za-z_-]{1,100}") ? key : (String) r.get("id")) + ".xml";
            if (xmlNames.contains(name)) {
                dbOrder.add(name);
            }
        });
        assertThat(orderedNames).as(label + " order").isEqualTo(dbOrder);
    }

    // ============================================================================ access, isolation, errors

    @Test
    void accessAndErrorsOverRealHttp() throws Exception {
        seedRandomCompany();
        Map<String, Object> notes = Map.of("companyId", a, "dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-30", "documentTypes", List.of("NFE"));
        // 401: no token, junk token
        assertThat(rawPost("/integrations/xmls/zip", notes, null).status).isEqualTo(401);
        assertThat(rawGet("/transport-documents/zip?companyId=" + a + "&issuedFrom=2026-11-01&issuedTo=2026-11-30", null).status).isEqualTo(401);
        assertThat(rawPost("/notas-servico/zip", Map.of("companyId", a), null).status).isEqualTo(401);
        assertThat(rawGet("/exports/xml/limits", null).status).isEqualTo(401);
        assertThat(rawPost("/integrations/xmls/zip", notes, "lixo.lixo.lixo").status).isEqualTo(401);
        // limits
        Resp limits = get("/exports/xml/limits", admin);
        assertThat(limits.status).isEqualTo(200);
        assertThat(limits.json.get("maxDocuments").asInt()).isEqualTo(40);
        // 404 other firm (admin of firm A calls company of B; admin of B calls A) on the three routes
        for (String company : new String[]{b}) {
            assertNotFound(post("/integrations/xmls/zip", merge(notes, Map.of("companyId", company)), admin));
            assertNotFound(get("/transport-documents/zip?companyId=" + company + "&issuedFrom=2026-11-01&issuedTo=2026-11-30", admin));
            assertNotFound(post("/notas-servico/zip", Map.of("companyId", company), admin));
        }
        assertNotFound(post("/integrations/xmls/zip", notes, adminB));
        assertNotFound(get("/transport-documents/zip?companyId=" + a + "&issuedFrom=2026-11-01&issuedTo=2026-11-30", adminB));
        assertNotFound(post("/notas-servico/zip", Map.of("companyId", a), adminB));
        // FISCAL: portfolio = A only; A2 is 404, A is 200 and has only A's documents
        assertNotFound(post("/integrations/xmls/zip", merge(notes, Map.of("companyId", a2)), fiscal));
        assertNotFound(get("/transport-documents/zip?companyId=" + a2 + "&issuedFrom=2026-11-01&issuedTo=2026-11-30", fiscal));
        assertNotFound(post("/notas-servico/zip", Map.of("companyId", a2), fiscal));
        Resp mine = post("/integrations/xmls/zip", merge(notes, Map.of("direction", "OUTBOUND")), fiscal);
        assertThat(mine.status).isEqualTo(200);
        for (String name : unzip(mine.body).keySet()) {
            if (name.endsWith(".xml")) {
                String key = name.substring(0, name.length() - 4);
                assertThat(jdbc.queryForObject("SELECT company_id FROM fiscal_documents WHERE access_key = ?", String.class, key)).isEqualTo(a);
            }
        }
        // nonexistent / malformed company ids: never a 500
        for (String company : new String[]{UUID.randomUUID().toString(), "nao-e-uuid", "' OR 1=1 --", "%", "a%0d%0ab", ""}) {
            Resp r = post("/integrations/xmls/zip", merge(notes, Map.of("companyId", company)), admin);
            assertThat(r.status).as("company '" + company + "' -> " + new String(r.body, StandardCharsets.UTF_8)).isIn(400, 404);
        }
        // hostile filter values are bound, not interpolated: 200 or 422, never 500
        for (String evil : new String[]{"%", "_", "' OR '1'='1", "x\r\nSet-Cookie: a=b", "a'; DROP TABLE fiscal_documents; --", "ção\u0000"}) {
            for (String field : new String[]{"participant", "numero"}) {
                Resp r = post("/integrations/xmls/zip", merge(notes, Map.of(field, evil)), admin);
                assertThat(r.status).as(field + "=" + evil).isIn(200, 422);
                assertThat(r.header("content-disposition") == null || !r.header("content-disposition").contains("\n")).isTrue();
            }
            Resp c = get("/transport-documents/zip?companyId=" + a + "&issuedFrom=2026-11-01&issuedTo=2026-11-30&search=" + enc(evil), admin);
            assertThat(c.status).as("cte search=" + evil).isIn(200, 422);
            Resp n = post("/notas-servico/zip", Map.of("companyId", a, "participant", evil, "numero", evil), admin);
            assertThat(n.status).as("nfse " + evil).isIn(200, 422);
        }
        // bad filters
        assertThat(post("/integrations/xmls/zip", merge(notes, Map.of("documentTypes", List.of("XYZ"))), admin).status).isEqualTo(400);
        assertThat(post("/integrations/xmls/zip", merge(notes, Map.of("cfops", List.of("12"))), admin).status).isEqualTo(400);
        Resp longCte = get("/transport-documents/zip?companyId=" + a + "&issuedFrom=2026-01-01&issuedTo=2027-01-05", admin);
        assertThat(longCte.status).isEqualTo(400);
        assertThat(longCte.json.get("code").asText()).isEqualTo("error.transport.filter.invalid");
        assertThat(get("/transport-documents/zip?companyId=" + a, admin).status).isEqualTo(400);
        // 422 empty
        Resp empty = post("/notas-servico/zip", Map.of("companyId", a, "direction", "INEXISTENTE"), admin);
        assertThat(empty.status).isEqualTo(422);
        assertThat(empty.json.get("code").asText()).isEqualTo("error.export.empty");
        assertThat(empty.json.get("total").asInt()).isEqualTo(0);
        Resp nothing = post("/integrations/xmls/zip", merge(notes, Map.of("dataEmissaoInicio", "2020-01-01", "dataEmissaoFim", "2020-01-02")), admin);
        assertThat(nothing.status).isEqualTo(422);
        assertThat(slotsInUse()).isZero();
    }

    @Test
    void limitIsExactAndNothingIsReadAboveIt() throws Exception {
        for (int i = 0; i < 40; i++) {
            nfe(big, "NFE", i % 2 == 0 ? "OUTBOUND" : "INBOUND", String.valueOf(i + 1), LocalDateTime.of(2026, 11, 1 + (i % 28), 10, i), "5102", "syn/" + i, false, false, false);
        }
        nfe(big, "NFE", "OUTBOUND", "99", LocalDateTime.of(2026, 10, 31, 12, 0), "5102", "syn/oct", false, false, false);
        Map<String, Object> nov = Map.of("companyId", big, "dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-30", "documentTypes", List.of("NFE"));
        int before = QaStorage.READS.get();
        Resp ok = post("/integrations/xmls/zip", nov, admin);
        assertThat(ok.status).isEqualTo(200);
        assertThat(ok.header("x-export-total")).isEqualTo("40");
        assertThat(unzip(ok.body).keySet().stream().filter(n -> n.endsWith(".xml"))).hasSize(40);
        assertThat(QaStorage.READS.get() - before).isEqualTo(40);
        int beforeRefused = QaStorage.READS.get();
        Resp tooMany = post("/integrations/xmls/zip", merge(nov, Map.of("dataEmissaoInicio", "2026-10-31")), admin);
        assertThat(tooMany.status).isEqualTo(422);
        assertThat(tooMany.json.get("code").asText()).isEqualTo("error.export.too.many");
        assertThat(tooMany.json.get("total").asInt()).isEqualTo(41);
        assertThat(tooMany.json.get("limit").asInt()).isEqualTo(40);
        assertThat(tooMany.json.get("message").asText()).contains("41").contains("40");
        assertThat(QaStorage.READS.get()).as("no file read when above the limit").isEqualTo(beforeRefused);
        assertThat(slotsInUse()).isZero();
    }

    // ============================================================================ concurrency and abort

    @Test
    void thirdSimultaneousExportGets429AndTheSlotsComeBack() throws Exception {
        seedRandomCompany();
        Map<String, Object> notes = Map.of("companyId", a, "dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-30", "documentTypes", List.of("NFE"));
        QaStorage.gate = new CountDownLatch(1);
        List<CompletableFuture<HttpResponse<byte[]>>> running = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            running.add(http.sendAsync(request("/integrations/xmls/zip", notes, i == 0 ? admin : fiscal), HttpResponse.BodyHandlers.ofByteArray()));
        }
        awaitSlots(2);
        Resp third = post("/integrations/xmls/zip", notes, admin);
        assertThat(third.status).isEqualTo(429);
        assertThat(third.json.get("code").asText()).isEqualTo("error.export.busy");
        assertThat(get("/transport-documents/zip?companyId=" + a + "&issuedFrom=2026-11-01&issuedTo=2026-11-30", admin).status).isEqualTo(429);
        assertThat(post("/notas-servico/zip", Map.of("companyId", a), admin).status).isEqualTo(429);
        QaStorage.gate.countDown();
        for (CompletableFuture<HttpResponse<byte[]>> f : running) {
            HttpResponse<byte[]> r = f.get(60, TimeUnit.SECONDS);
            assertThat(r.statusCode()).isEqualTo(200);
            assertThat(unzip(r.body())).containsKey("_filtros.txt");
        }
        awaitSlots(0);
        assertThat(post("/integrations/xmls/zip", notes, admin).status).isEqualTo(200);
    }

    @Test
    void clientThatAbortsTheDownloadGivesTheSlotBack() throws Exception {
        for (int i = 0; i < 40; i++) {
            nfe(big, "NFE", "OUTBOUND", String.valueOf(i + 1), LocalDateTime.of(2026, 11, 1 + (i % 28), 10, i), "5102", "syn/" + i, false, false, false);
        }
        QaStorage.latencyMs = 150;
        String body = json.writeValueAsString(Map.of("companyId", big, "dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-30", "documentTypes", List.of("NFE")));
        for (int round = 0; round < 3; round++) {
            try (Socket socket = new Socket("localhost", port)) {
                OutputStream out = socket.getOutputStream();
                out.write(("POST /taxify-service/api/v1/integrations/xmls/zip HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer " + admin
                        + "\r\nContent-Type: application/json\r\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\nConnection: close\r\n\r\n" + body)
                        .getBytes(StandardCharsets.UTF_8));
                out.flush();
                InputStream in = socket.getInputStream();
                byte[] buf = new byte[4096];
                assertThat(in.read(buf)).isPositive(); // headers (and maybe first bytes) arrived
                awaitSlots(1);
                socket.setSoLinger(true, 0); // RST on close = the browser cancelled
            }
            awaitSlots(0);
        }
        // two slots, two aborted at once, then a new one is accepted
        assertThat(post("/integrations/xmls/zip", Map.of("companyId", big, "dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-30"), admin).status).isEqualTo(200);
        boolean abortedLogged = logs.list.stream().anyMatch(e -> e.getFormattedMessage().startsWith("xml.export.aborted"));
        System.out.println("QA-EXZ xml.export.aborted logged after client abort: " + abortedLogged);
    }

    /** Only with -Dqa.front=true: seeds, prints the port and the logins, waits for the stop file (the front runs against it). */
    @Test
    void serveForTheFront() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("qa.front"));
        seedRandomCompany();
        for (int i = 0; i < 45; i++) {
            nfe(big, "NFE", i % 2 == 0 ? "OUTBOUND" : "INBOUND", String.valueOf(i + 1), LocalDateTime.of(2026, 11, 1 + (i % 28), 10, i), "5102", "syn/" + i, false, false, false);
        }
        QaStorage.latencyMs = Long.getLong("qa.front.latency", 0);
        String gestao = it.user(jdbc.queryForObject("SELECT accounting_firm_id FROM companies WHERE id = ?", String.class, a), "gestao", "EMPLOYEE", "MANAGEMENT");
        it.portfolio(gestao, a);
        java.nio.file.Path stop = java.nio.file.Path.of(System.getProperty("qa.stopFile"));
        System.out.println("QA-FRONT port=" + port + " prefix=" + it.prefix + " password=" + ReformItSupport.PASSWORD + " companyA=" + a
                + " companyA2=" + a2 + " companyBig=" + big);
        System.out.flush();
        long until = System.currentTimeMillis() + 90 * 60_000L;
        while (!java.nio.file.Files.exists(stop) && System.currentTimeMillis() < until) {
            Thread.sleep(1000);
        }
    }

    // ============================================================================ helpers

    private void awaitSlots(int expected) throws Exception {
        long until = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < until) {
            if (slotsInUse() == expected) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(slotsInUse()).as("slots in use").isEqualTo(expected);
    }

    private int slotsInUse() {
        return exporter.slotsInUse();
    }

    private void assertNotFound(Resp r) {
        assertThat(r.status).as(new String(r.body, StandardCharsets.UTF_8)).isEqualTo(404);
        assertThat(r.json.get("code").asText()).isEqualTo("error.Company.not.found");
    }

    private static Map<String, Object> merge(Map<String, Object> first, Map<String, Object> second) {
        Map<String, Object> all = new LinkedHashMap<>(first);
        all.putAll(second);
        return all;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private record Resp(int status, java.net.http.HttpHeaders headers, byte[] body, JsonNode json) {
        String header(String name) {
            return headers.firstValue(name).orElse(null);
        }
    }

    private HttpRequest request(String path, Map<String, Object> body, String token) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(URL.formatted(port) + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return b.build();
    }

    private Resp rawPost(String path, Map<String, Object> body, String token) throws Exception {
        return wrap(http.send(request(path, body, token), HttpResponse.BodyHandlers.ofByteArray()));
    }

    private Resp rawGet(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(URL.formatted(port) + path)).GET();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return wrap(http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray()));
    }

    private Resp post(String path, Map<String, Object> body, String token) throws Exception {
        return rawPost(path, body, token);
    }

    private Resp postJson(String path, Map<String, Object> body, String token) throws Exception {
        Resp r = rawPost(path, body, token);
        assertThat(r.status).as(path + " " + new String(r.body, StandardCharsets.UTF_8)).isEqualTo(200);
        return r;
    }

    private Resp get(String path, String token) throws Exception {
        return rawGet(path, token);
    }

    private Resp wrap(HttpResponse<byte[]> r) {
        JsonNode node = null;
        String type = r.headers().firstValue("content-type").orElse("");
        if (type.contains("json")) {
            node = json.readTree(new String(r.body(), StandardCharsets.UTF_8));
        }
        return new Resp(r.statusCode(), r.headers(), r.body(), node);
    }

    private static Map<String, String> unzip(byte[] zip) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                assertThat(entries).as("duplicate entry " + entry.getName()).doesNotContainKey(entry.getName());
                entries.put(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    // ============================================================================ data

    private void seedRandomCompany() {
        Random random = new Random(20261202);
        String[] cfops = {"5102", "6102", "5405", "1102", "2102"};
        String[] review = {"PENDING", "REVIEWED", "DIVERGENT"};
        String[] sources = {"SIEG", "SEFAZ_DIST", "UPLOAD"};
        for (int i = 1; i <= 34; i++) {
            nfe(a, random.nextInt(10) < 3 ? "NFCE" : "NFE", random.nextBoolean() ? "OUTBOUND" : "INBOUND", String.valueOf(i),
                    LocalDateTime.of(2026, 11, 1 + random.nextInt(30), random.nextInt(24), random.nextInt(60)),
                    cfops[random.nextInt(cfops.length)], "<nota n=\"" + i + "\"/>", random.nextInt(10) == 0, random.nextInt(8) == 0,
                    random.nextInt(20) == 0, review[random.nextInt(3)], sources[random.nextInt(3)], random.nextInt(15) == 0);
        }
        for (int i = 1; i <= 14; i++) {
            cte(a, String.valueOf(100 + i), random.nextBoolean() ? "TAKER" : "ISSUER", random.nextInt(3) == 0 ? "CANCELED" : "AUTHORIZED",
                    sources[random.nextInt(3)], random.nextInt(10) == 0, random.nextInt(12) == 0);
        }
        for (int i = 1; i <= 14; i++) {
            nfse(a, String.valueOf(200 + i), random.nextBoolean() ? "TAKER" : "ISSUER", random.nextInt(3) == 0, "SP/3550308/" + i,
                    random.nextInt(10) == 0, random.nextInt(8) == 0);
        }
        nfe(a2, "NFE", "OUTBOUND", "1", LocalDateTime.of(2026, 11, 5, 10, 0), "5102", "<a2/>", false, false, false);
        nfe(b, "NFE", "OUTBOUND", "1", LocalDateTime.of(2026, 11, 5, 10, 0), "5102", "<b/>", false, false, false);
    }

    private String nextKey(String model) {
        return String.format("26261098765432000198%s%03d%09d1%08d0", model, 1, ++serial, serial);
    }

    private void nfe(String company, String type, String direction, String number, LocalDateTime issuedAt, String cfop, String content,
                     boolean rectified, boolean purged, boolean deleted) {
        nfe(company, type, direction, number, issuedAt, cfop, content, rectified, purged, deleted, "PENDING", "SIEG", false);
    }

    private void nfe(String company, String type, String direction, String number, LocalDateTime issuedAt, String cfop, String content,
                     boolean rectified, boolean purged, boolean deleted, String reviewStatus, String source, boolean noPath) {
        String id = UUID.randomUUID().toString();
        String key = nextKey("NFCE".equals(type) ? "65" : "55");
        String path = content.startsWith("syn/") ? content : purged ? "xml/expurgado.xml"
                : noPath ? null : storage().store(UUID.fromString(company), key, content.getBytes(StandardCharsets.UTF_8));
        boolean outbound = "OUTBOUND".equals(direction);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, xml_file_path, xml_purged_at, direction, company_role, status, issue_date, metadata_version, number, series,"
                        + " issuer_name, issuer_document, issuer_document_type, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount, review_status)"
                        + " VALUES (?, ?, ?, 'it', ?, ?, ?, ?, ?, ?, ?, ?, ?, 'AUTHORIZED', ?, 0, ?, '1', 'Fornecedor Ficticio',"
                        + " '12345678000195', 'CNPJ', 'Comercio Ficticio', '11222333000181', 'CNPJ', 100, 12, 0, 0, 0, 0, ?)",
                id, deleted, Timestamp.valueOf(NOW), type, "NFCE".equals(type) ? "65" : "55", source, company, key, path,
                purged ? Timestamp.valueOf(NOW.minusDays(1)) : null, direction, outbound ? "ISSUER" : "RECIPIENT",
                Timestamp.valueOf(issuedAt), number, reviewStatus);
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, cfop, effective_cfop, total_amount,"
                        + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, 1, 'P-1', ?, ?, 100, 12, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), id, cfop, cfop);
        if (rectified && path != null && !purged && !content.startsWith("syn/")) {
            jdbc.update("UPDATE fiscal_documents SET rectified_file_path = ? WHERE id = ?",
                    storage().store(UUID.fromString(company), key + "-r", "<retificada/>".getBytes(StandardCharsets.UTF_8)), id);
        }
    }

    @Autowired
    private FiscalXmlFileStorage storageBean;

    private FiscalXmlFileStorage storage() {
        return storageBean;
    }

    private void cte(String company, String number, String role, String status, String source, boolean purged, boolean noPath) {
        String key = nextKey("57");
        String path = purged ? "xml/expurgado.xml" : noPath ? null
                : storage().store(UUID.fromString(company), key, "<cte/>".getBytes(StandardCharsets.UTF_8));
        boolean taker = "TAKER".equals(role);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, xml_file_path, xml_purged_at, direction, company_role, status, issue_date, metadata_version, number, series,"
                        + " issuer_name, issuer_document, issuer_document_type, total_amount, cte_is_issuer, cte_is_taker)"
                        + " VALUES (?, 0, ?, 'it', 'CTE', '57', ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, '1', 'Transportadora Ficticia',"
                        + " '33444555000181', 'CNPJ', 80, ?, ?)",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), source, company, key, path,
                purged ? Timestamp.valueOf(NOW.minusDays(1)) : null, taker ? "INBOUND" : "OUTBOUND",
                taker ? "RECIPIENT" : "ISSUER", status, Timestamp.valueOf(LocalDateTime.of(2026, 11, 3 + Integer.parseInt(number) % 20, 10, 0)),
                number, !taker, taker);
    }

    private void nfse(String company, String number, String role, boolean issWithheld, String syntheticKey, boolean purged, boolean noPath) {
        String path = purged ? "xml/expurgado.xml" : noPath ? null
                : storage().store(UUID.fromString(company), "nfse-" + number, "<nfse/>".getBytes(StandardCharsets.UTF_8));
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                        + " access_key, model, number, xml_file_path, xml_purged_at, direction, status, issue_date, company_role, metadata_version,"
                        + " issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type,"
                        + " recipient_name, total_amount, nfse_competence, iss_withheld, withheld_iss_amount, nfse_pis_cofins_withheld)"
                        + " VALUES (?, 0, ?, 'it', 'NFSE', 'SIEG', ?, ?, NULL, ?, ?, ?, ?, 'AUTHORIZED', ?, ?, 6, '11222333000181', 'CNPJ',"
                        + " 'Prestador Ficticio', '44555666000199', 'CNPJ', 'Tomador Ficticio', 1000.00, ?, ?, ?, 0)",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), company, syntheticKey + "/" + number, number, path,
                purged ? Timestamp.valueOf(NOW.minusDays(1)) : null, "TAKER".equals(role) ? "INBOUND" : "OUTBOUND",
                Timestamp.valueOf(LocalDateTime.of(2026, 11, 3 + Integer.parseInt(number) % 20, 11, 0)), role,
                Date.valueOf("2026-11-01"), issWithheld, issWithheld ? new java.math.BigDecimal("50.00") : null);
    }
}
