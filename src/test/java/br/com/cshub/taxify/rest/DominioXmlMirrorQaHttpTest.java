package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

/**
 * QA da spec 2026-12-10 (XML com CFOP espelho para o Dominio) por HTTP real: servidor em porta aleatoria, java.net.http,
 * MySQL descartavel, chave ligada, semaforo de 2. XMLs ficticios. Cobre o caso retificado 2124 -> 6124, o 5102 -> 2102 ->
 * 6102 (operationChanged=false), o 1556 com fornecedor 5102 (aviso), nota nao retificada byte a byte, motivos de fora,
 * isolamento, 401, e a concorrencia que nao tinha teste: CT-XES-14, 21 e 28.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.dominio-export.enabled=true", "taxify.dominio-export.xml-mirror-enabled=true",
        "taxify.dominio-export.max-concurrent=2", "taxify.dominio-export.layout.species-code-nfe=36",
        "taxify.dominio-export.layout.situation-code-regular=0", "taxify.dominio-export.layout.tax-code-icms=1"})
class DominioXmlMirrorQaHttpTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 9, 0);
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final String F1 = "11444777000161";
    private static final String CNPJ_E = "11222333000181";

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private FiscalXmlFileStorage realStorage;
    @MockitoSpyBean
    private FiscalXmlFileStorage storage;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private ReformItSupport it;
    private String companyE;
    private int keySerial;
    private final Map<String, String> ids = new LinkedHashMap<>();
    private final Map<String, Path> originals = new LinkedHashMap<>();
    private final Map<String, Path> rectified = new LinkedHashMap<>();
    private final AtomicBoolean hold = new AtomicBoolean();
    private final CountDownLatch gate = new CountDownLatch(1);
    private final CountDownLatch entered = new CountDownLatch(2);

    record Item(int number, String code, String supplierCfop, String effectiveCfop, String fileCfop) {
    }

    record Resp(int status, byte[] raw, Map<String, List<String>> headers) {
        String text() {
            return new String(raw, StandardCharsets.UTF_8);
        }

        String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).map(e -> e.getValue().get(0)).findFirst().orElse(null);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(null, json, jdbc, passwordEncoder, NOW, "qaxes");
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"), "somente MySQL local: " + url);
        logs.start();
        root.addAppender(logs);
        String firmA = it.firm("Escritorio A", "ACTIVE");
        companyE = it.company(firmA, "Comercio Exemplo Ltda", CNPJ_E, null);
        String firmB = it.firm("Escritorio B", "ACTIVE");
        it.company(firmB, "Empresa G Ltda", ReformItSupport.randomCnpj(), null);
        it.user(firmA, "admin", "ADMIN", null);
        String fiscalIn = it.user(firmA, "fiscal.in", "EMPLOYEE", "FISCAL");
        it.portfolio(fiscalIn, companyE);
        it.user(firmA, "fiscal.out", "EMPLOYEE", "FISCAL");
        it.user(firmB, "admin.b", "ADMIN", null);

        note("9101", "2026-11-03T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "KIT-01", "6124", "2124", "2124"));
        note("9102", "2026-11-04T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "ARR-01", "5102", "2102", "2102"));
        note("9103", "2026-11-05T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "LUVA-01", "5102", "1556", "1556"));
        note("9104", "2026-11-06T10:00", "AUTHORIZED", "RECIPIENT", null, false, new Item(1, "KIT-01", "6124", "6124", "6124"));
        note("9111", "2026-11-10T10:00", "CANCELED", "RECIPIENT", null, false, new Item(1, "KIT-01", "6124", "6124", "6124"));
        note("9112", "2026-11-11T10:00", "AUTHORIZED", "ISSUER", null, false, new Item(1, "KIT-01", "6124", "6124", "6124"));
        note("9113", "2026-11-12T10:00", "AUTHORIZED", "RECIPIENT", "DIVERGENT", false, new Item(1, "KIT-01", "6124", "6124", "6124"));
        note("9106", "2026-11-13T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "KIT-01", "5405", "6405", "6405"));
    }

    @AfterEach
    void tearDown() {
        root.detachAppender(logs);
        gate.countDown();
        if (it != null) {
            it.removeAll();
        }
    }

    // ------------------------------------------------------------------ (b)

    @Test
    void previewAndZipByRealHttp() throws Exception {
        assertThat(post("/dominio-exports/xml/preview", null, body(companyE)).status()).isEqualTo(401);
        assertThat(post("/dominio-exports/xml", null, body(companyE)).status()).isEqualTo(401);
        String admin = token("admin");
        Resp pr = post("/dominio-exports/xml/preview", admin, body(companyE));
        assertThat(pr.status()).as(pr.text()).isEqualTo(200);
        JsonNode preview = json.readTree(pr.raw());
        assertThat(preview.get("notesInFilter").asInt()).isEqualTo(8);
        assertThat(preview.get("exportableNotes").asInt()).isEqualTo(4);
        assertThat(preview.get("byVersion").get("ORIGINAL").asInt()).isEqualTo(1);
        assertThat(preview.get("byVersion").get("RETIFICADA_COM_ESPELHO").asInt()).isEqualTo(3);
        assertThat(preview.get("mirroredItems").asInt()).isEqualTo(3);
        String excluded = preview.get("excludedByReason").toString();
        assertThat(excluded).contains("CANCELADA", "EMISSAO_PROPRIA", "DIVERGENTE", "CFOP_RETIFICADO_SAIDA");
        assertThat(preview.get("warnings").toString()).contains("ESPELHO_DIFERENTE_DO_FORNECEDOR");
        Map<String, JsonNode> byNumber = new LinkedHashMap<>();
        for (JsonNode item : preview.get("items").get("content")) {
            byNumber.put(item.get("number").asText(), item);
        }
        JsonNode i9101 = byNumber.get("9101");
        assertThat(i9101.get("mirrorCfop").asText()).isEqualTo("6124");
        assertThat(i9101.get("sameAsSupplier").asBoolean()).isTrue();
        assertThat(i9101.get("operationChanged").asBoolean()).isFalse();
        JsonNode i9102 = byNumber.get("9102");
        assertThat(i9102.get("supplierCfop").asText()).isEqualTo("5102");
        assertThat(i9102.get("rectifiedCfop").asText()).isEqualTo("2102");
        assertThat(i9102.get("mirrorCfop").asText()).isEqualTo("6102");
        assertThat(i9102.get("sameAsSupplier").asBoolean()).isFalse();
        assertThat(i9102.get("operationChanged").asBoolean()).as("5102->2102->6102 e a mesma operacao").isFalse();
        JsonNode i9103 = byNumber.get("9103");
        assertThat(i9103.get("mirrorCfop").asText()).isEqualTo("5556");
        assertThat(i9103.get("operationChanged").asBoolean()).isTrue();
        assertThat(byNumber.get("9106").get("status").asText()).isEqualTo("CFOP_RETIFICADO_SAIDA");
        assertThat(byNumber.get("9106").get("mirrorCfop").isNull()).isTrue();

        Map<String, String> before = snapshot();
        long files = storageFiles();
        Resp zr = post("/dominio-exports/xml", admin, body(companyE));
        assertThat(zr.status()).isEqualTo(200);
        assertThat(zr.header("Content-Type")).isEqualTo("application/zip");
        assertThat(zr.header("Cache-Control")).contains("no-store");
        assertThat(zr.header("X-Export-Notes")).isEqualTo("4");
        assertThat(zr.header("X-Export-Mirrored-Items")).isEqualTo("3");
        Map<String, byte[]> zip = unzip(zr.raw());
        byte[] m9101 = zip.get(nameOf("9101"));
        byte[] base = Files.readAllBytes(rectified.get("9101"));
        assertThat(m9101).hasSameSizeAs(base);
        assertThat(diff(base, m9101)).isEqualTo(1);
        assertThat(new String(m9101, StandardCharsets.UTF_8)).contains("<CFOP>6124</CFOP>");
        assertThat(new String(zip.get(nameOf("9102")), StandardCharsets.UTF_8)).contains("<CFOP>6102</CFOP>");
        assertThat(new String(zip.get(nameOf("9103")), StandardCharsets.UTF_8)).contains("<CFOP>5556</CFOP>");
        assertThat(zip.get(nameOf("9104"))).as("nota nao retificada: byte a byte").isEqualTo(Files.readAllBytes(originals.get("9104")));
        String out = new String(zip.get("_fora-da-exportacao.csv"), StandardCharsets.UTF_8);
        assertThat(out).contains("CANCELADA", "EMISSAO_PROPRIA", "DIVERGENTE", "CFOP_RETIFICADO_SAIDA", "1:6405");
        assertThat(new String(zip.get("_memoria-cfop-espelho.csv"), StandardCharsets.UTF_8)).contains(";5102;2102;6102;");
        assertThat(storageFiles()).isEqualTo(files);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(zip.get("_leia-me.txt")).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dominio_exports WHERE company_id = ? AND format = 'XML_ESPELHO'", Integer.class, companyE)).isEqualTo(1);

        // fiscal: in portfolio 200, out of portfolio 404; other firm 404
        assertThat(post("/dominio-exports/xml/preview", token("fiscal.in"), body(companyE)).status()).isEqualTo(200);
        Resp out404 = post("/dominio-exports/xml", token("fiscal.out"), body(companyE));
        assertThat(out404.status()).isEqualTo(404);
        assertThat(out404.text()).contains("error.Company.not.found");
        assertThat(post("/dominio-exports/xml/preview", token("admin.b"), body(companyE)).status()).isEqualTo(404);
        assertThat(post("/dominio-exports/xml", token("admin.b"), body(companyE)).status()).isEqualTo(404);
        // identifier tricks never reach SQL: 404/400, never 500
        for (String bad : new String[]{"' OR 1=1 --", "%", "abc\r\ndef", "00000000-0000-0000-0000-000000000000"}) {
            int status = post("/dominio-exports/xml/preview", admin, body(bad)).status();
            assertThat(status).as(bad).isBetween(400, 404);
        }
        noSensitiveLog();
    }

    // ------------------------------------------------------------------ (c)

    /** CT-XES-14: a rule saved during the export (new rectified file, new effective_cfop) does not break the running export. */
    @Test
    void ct14RuleSavedDuringTheExport() throws Exception {
        String admin = token("admin");
        CountDownLatch inRead = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        String held = rectified.get("9101").toString();
        doAnswer(call -> {
            if (held.equals(call.getArgument(0))) {
                inRead.countDown();
                release.await(30, TimeUnit.SECONDS);
            }
            return call.callRealMethod();
        }).when(storage).read(anyString());
        CompletableFuture<Resp> export = CompletableFuture.supplyAsync(() -> unchecked(() -> post("/dominio-exports/xml", admin, body(companyE))));
        assertThat(inRead.await(30, TimeUnit.SECONDS)).isTrue();
        // the listener of the rule: new rectified file, new pointer and effective CFOP
        String key = jdbc.queryForObject("SELECT access_key FROM fiscal_documents WHERE id = ?", String.class, ids.get("9101"));
        String newPath = realStorage.storeRectified(UUID.fromString(companyE), key,
                xml(key, new Item[]{new Item(1, "KIT-01", "6124", "2556", "2556")}, true).getBytes(StandardCharsets.UTF_8));
        jdbc.update("UPDATE fiscal_documents SET rectified_file_path = ? WHERE id = ?", newPath, ids.get("9101"));
        jdbc.update("UPDATE fiscal_document_items SET effective_cfop = '2556' WHERE document_id = ?", ids.get("9101"));
        release.countDown();
        Resp resp = export.get(60, TimeUnit.SECONDS);
        assertThat(resp.status()).isEqualTo(200);
        Map<String, byte[]> zip = unzip(resp.raw());
        assertThat(new String(zip.get(nameOf("9101")), StandardCharsets.UTF_8)).contains("<CFOP>6124</CFOP>").doesNotContain("2556");
        assertThat(new String(zip.get("_fora-da-exportacao.csv"), StandardCharsets.UTF_8)).doesNotContain("RETIFICADA_INCONSISTENTE");
        assertThat(Files.exists(rectified.get("9101"))).as("arquivo anterior continua no storage").isTrue();
    }

    /** CT-XES-21: slots shared between formats; the third export (TXT or XML) is 429, and the preview is not. */
    @Test
    void ct21ThirdExportIs429() throws Exception {
        String admin = token("admin");
        hold.set(true);
        doAnswer(call -> {
            if (hold.get()) {
                entered.countDown();
                gate.await(60, TimeUnit.SECONDS);
            }
            return call.callRealMethod();
        }).when(storage).read(anyString());
        CompletableFuture<Resp> a = CompletableFuture.supplyAsync(() -> unchecked(() -> post("/dominio-exports/xml", admin, body(companyE))));
        CompletableFuture<Resp> b = CompletableFuture.supplyAsync(() -> unchecked(() -> post("/dominio-exports/xml", admin, body(companyE))));
        assertThat(entered.await(60, TimeUnit.SECONDS)).isTrue();
        Resp txt = post("/dominio-exports", admin, body(companyE));
        assertThat(txt.status()).isEqualTo(429);
        assertThat(txt.text()).contains("error.export.busy");
        Resp third = post("/dominio-exports/xml", admin, body(companyE));
        assertThat(third.status()).isEqualTo(429);
        assertThat(third.text()).contains("error.export.busy");
        assertThat(post("/dominio-exports/xml/preview", admin, body(companyE)).status()).as("a previa nao usa slot").isEqualTo(200);
        hold.set(false);
        gate.countDown();
        assertThat(a.get(60, TimeUnit.SECONDS).status()).isEqualTo(200);
        assertThat(b.get(60, TimeUnit.SECONDS).status()).isEqualTo(200);
        assertThat(post("/dominio-exports/xml", admin, body(companyE)).status()).as("slot liberado").isEqualTo(200);
    }

    /** CT-XES-28 (within one JVM): two simultaneous exports of the same company, same content, two history rows. */
    @Test
    void ct28TwoSimultaneousExportsSameContent() throws Exception {
        String admin = token("admin");
        CompletableFuture<Resp> a = CompletableFuture.supplyAsync(() -> unchecked(() -> post("/dominio-exports/xml", admin, body(companyE))));
        CompletableFuture<Resp> b = CompletableFuture.supplyAsync(() -> unchecked(() -> post("/dominio-exports/xml", admin, body(companyE))));
        Resp ra = a.get(60, TimeUnit.SECONDS);
        Resp rb = b.get(60, TimeUnit.SECONDS);
        assertThat(ra.status()).isEqualTo(200);
        assertThat(rb.status()).isEqualTo(200);
        Map<String, byte[]> za = unzip(ra.raw());
        Map<String, byte[]> zb = unzip(rb.raw());
        assertThat(za.get("_arquivos.csv")).isEqualTo(zb.get("_arquivos.csv"));
        assertThat(za.keySet()).isEqualTo(zb.keySet());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dominio_exports WHERE company_id = ?", Integer.class, companyE)).isEqualTo(2);
        assertThat(ra.header("X-Export-Id")).isNotEqualTo(rb.header("X-Export-Id"));
    }

    // ------------------------------------------------------------------ helpers

    private void noSensitiveLog() {
        for (ILoggingEvent event : List.copyOf(logs.list)) {
            String text = event.getFormattedMessage();
            assertThat(text).doesNotContain(CNPJ_E).doesNotContain(F1).doesNotContain("@exemplo.test").doesNotContain("2626114447770001");
        }
    }

    private interface Thrower<T> {
        T get() throws Exception;
    }

    private static <T> T unchecked(Thrower<T> t) {
        try {
            return t.get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private String body(String company) {
        return "{\"companyId\":" + json.writeValueAsString(company) + ",\"dataEmissaoInicio\":\"2026-11-01\",\"dataEmissaoFim\":\"2026-11-30\"}";
    }

    private Resp post(String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        HttpResponse<byte[]> r = http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        return new Resp(r.statusCode(), r.body(), r.headers().map());
    }

    private String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((it.login(login) + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/auth"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    private String nameOf(String number) {
        return jdbc.queryForObject("SELECT access_key FROM fiscal_documents WHERE id = ?", String.class, ids.get(number)) + ".xml";
    }

    private long storageFiles() throws Exception {
        long total = 0;
        for (Path folder : java.util.stream.Stream.concat(originals.values().stream(), rectified.values().stream()).map(Path::getParent).distinct().toList()) {
            try (var files = Files.walk(folder)) {
                total += files.filter(Files::isRegularFile).count();
            }
        }
        return total;
    }

    private Map<String, String> snapshot() throws Exception {
        Map<String, String> all = new LinkedHashMap<>();
        for (Path path : java.util.stream.Stream.concat(originals.values().stream(), rectified.values().stream()).toList()) {
            all.put(path.toString(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
        }
        return all;
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                entries.put(entry.getName(), in.readAllBytes());
            }
        }
        return entries;
    }

    private static int diff(byte[] first, byte[] second) {
        int count = 0;
        for (int index = 0; index < first.length; index++) {
            if (first[index] != second[index]) {
                count++;
            }
        }
        return count;
    }

    private static String xml(String key, Item[] items, boolean useFileCfop) {
        StringBuilder det = new StringBuilder();
        for (Item item : items) {
            det.append("<det nItem=\"").append(item.number()).append("\"><prod><cProd>").append(item.code()).append("</cProd><CFOP>")
                    .append(useFileCfop ? item.fileCfop() : item.supplierCfop()).append("</CFOP><vProd>10.00</vProd></prod></det>\n");
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\"><NFe><infNFe Id=\"NFe"
                + key + "\"><ide><idDest>2</idDest></ide><emit><CNPJ>" + F1 + "</CNPJ></emit>\n" + det
                + "</infNFe><Signature><SignatureValue>AAAA</SignatureValue></Signature></NFe></nfeProc>\n";
    }

    private void note(String number, String issuedAt, String status, String role, String review, boolean isRectified, Item... items)
            throws Exception {
        String id = UUID.randomUUID().toString();
        String key = String.format("26261144477700016155001%09d1%08d0", Integer.parseInt(number), ++keySerial);
        Path original = Path.of(realStorage.store(UUID.fromString(companyE), key, xml(key, items, false).getBytes(StandardCharsets.UTF_8)));
        originals.put(number, original);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, series, access_key,"
                        + " issuer_name, issuer_document, issuer_document_type, recipient_name, recipient_document, recipient_document_type,"
                        + " review_status, total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount,"
                        + " header_destination_type)"
                        + " VALUES (?, 0, ?, 'qa', 'NFE', '55', 'SIEG', ?, ?, 'INBOUND', ?, ?, ?, 0, ?, '1', ?, 'Fornecedor Exemplo', ?, 'CNPJ',"
                        + " 'Comercio Exemplo Ltda', ?, 'CNPJ', ?, 10, 0, 0, 0, 0, 0, '2')",
                id, Timestamp.valueOf(NOW), companyE, original.toString(), role, status, Timestamp.valueOf(LocalDateTime.parse(issuedAt)), number,
                key, F1, CNPJ_E, review);
        for (Item item : items) {
            jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, description, cfop, effective_cfop,"
                            + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, 10, 0, 0, 0, 0, 0)",
                    UUID.randomUUID().toString(), id, item.number(), item.code(), "Produto " + item.code(), item.supplierCfop(),
                    item.effectiveCfop());
        }
        if (isRectified) {
            Path file = Path.of(realStorage.store(UUID.fromString(companyE), "RECT" + key, xml(key, items, true).getBytes(StandardCharsets.UTF_8)));
            rectified.put(number, file);
            jdbc.update("UPDATE fiscal_documents SET rectified_file_path = ?, last_rectification_checked_at = ? WHERE id = ?",
                    file.toString(), Timestamp.valueOf(LocalDateTime.of(2026, 12, 9, 9, 0)), id);
        }
        ids.put(number, id);
    }
}
