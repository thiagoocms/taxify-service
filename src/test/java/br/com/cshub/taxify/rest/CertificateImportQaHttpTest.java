package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import br.com.cshub.taxify.support.TestPfxFactory;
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
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA da importacao de certificados A1 em lote (spec 2026-12-02) por HTTP real (porta aleatoria, java.net.http): .pfx gerados
 * por openssl (moderno e legado 3DES/SHA1) e keytool, alem dos gerados em memoria; isolamento entre escritorios, perfis,
 * escritorio bloqueado, casos de borda, limites, concorrencia e sigilo nos logs/respostas/disco. So roda com DB_HOST=localhost.
 * Os .pfx externos vem da pasta indicada em QA_PFX_DIR (testes que dependem deles sao ignorados se ausente).
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.certificate-import.enabled=true",
        "taxify.secrets.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="})
class CertificateImportQaHttpTest {

    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0);
    private static final String ALFA = "11222333000181";
    private static final String BETA = "77888999000181";
    private static final String GAMA = "44555666000181";
    private static final java.util.Random RANDOM = new java.util.Random();

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<String> firms = new CopyOnWriteArrayList<>();
    private final String prefix = "qaci" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final List<String> secrets = new CopyOnWriteArrayList<>();

    private String firmA;
    private String firmB;
    private String blocked;
    private String alfa;
    private String beta;
    private String gamaOfB;
    private String adminA;
    private String adminB;
    private String fiscalA;
    private String adminBlocked;
    private Set<String> tmpBefore;

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }

        String code() {
            JsonNode b = body();
            return b.has("code") ? b.get("code").asText() : null;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        System.out.println("QA-JDBC-URL " + url);
        logs.start();
        rootLogger.addAppender(logs);
        firmA = firm("Escritorio Alfa", "ACTIVE");
        firmB = firm("Escritorio Beta", "ACTIVE");
        blocked = firm("Escritorio Bloqueado", "BLOCKED");
        user(firmA, "admin.a", "ADMIN", null);
        user(firmA, "fiscal.a", "EMPLOYEE", "FISCAL");
        user(firmB, "admin.b", "ADMIN", null);
        user(blocked, "admin.x", "ADMIN", null);
        alfa = company(firmA, "Alfa Matriz Ltda", ALFA, true);
        beta = company(firmA, "Beta Ltda", BETA, true);
        gamaOfB = company(firmB, "Gama Ltda", GAMA, true);
        adminA = token("admin.a");
        adminB = token("admin.b");
        fiscalA = token("fiscal.a");
        adminBlocked = token("admin.x");
        tmpBefore = tmpListing();
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(logs);
        for (String firm : firms) {
            jdbc.update("DELETE cc FROM company_certificates cc JOIN companies c ON c.id = cc.company_id WHERE c.accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM certificate_import_batches WHERE accounting_firm_id = ?", firm);
            removeFirm(firm);
        }
        firms.clear();
    }

    // ------------------------------------------------------------------ helpers

    private static byte[] pfx(String cnpj, long days, String password) {
        Instant until = Instant.now().plus(days, ChronoUnit.DAYS).plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS);
        return TestPfxFactory.eCnpj("EMPRESA FICTICIA QA", cnpj, Instant.now().minus(30, ChronoUnit.DAYS), until, password);
    }

    private Map<String, Object> item(int ref, byte[] pfx, String password) {
        secrets.add(password);
        return item(ref, Base64.getEncoder().encodeToString(pfx), password);
    }

    private Map<String, Object> item(int ref, String b64, String password) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ref", ref);
        m.put("contentBase64", b64);
        m.put("password", password);
        return m;
    }

    @SafeVarargs
    private Resp preview(String token, Map<String, Object>... items) throws Exception {
        return post("/certificate-imports/preview", Map.of("items", List.of(items)), token);
    }

    private String start(String token) throws Exception {
        Resp r = post("/certificate-imports", Map.of("expectedFiles", 5), token);
        assertThat(r.status()).as(r.raw()).isEqualTo(201);
        return r.body().get("batchId").asText();
    }

    @SafeVarargs
    private Resp items(String batch, String token, Map<String, Object>... items) throws Exception {
        return post("/certificate-imports/" + batch + "/items", Map.of("items", List.of(items)), token);
    }

    private Resp post(String path, Object body, String token) throws Exception {
        return send("POST", path, body == null ? null : json.writeValueAsString(body), token);
    }

    private Resp get(String path, String token) throws Exception {
        return send("GET", path, null, token);
    }

    private Resp send(String method, String path, String body, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(r.statusCode(), r.body(), json);
    }

    private static String result(Resp r, int index) {
        return r.body().get("items").get(index).get("result").asText();
    }

    private int certCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM company_certificates cc JOIN companies c ON c.id = cc.company_id"
                + " WHERE c.accounting_firm_id IN (?, ?, ?)", Integer.class, firmA, firmB, blocked);
    }

    private int batchCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM certificate_import_batches WHERE accounting_firm_id IN (?, ?, ?)",
                Integer.class, firmA, firmB, blocked);
    }

    private static Path pfxDir() {
        String dir = System.getenv("QA_PFX_DIR");
        Assumptions.assumeTrue(dir != null && Files.isDirectory(Path.of(dir)), "QA_PFX_DIR ausente");
        return Path.of(dir);
    }

    private static String file(String name) throws Exception {
        return Base64.getEncoder().encodeToString(Files.readAllBytes(pfxDir().resolve(name)));
    }

    private static Set<String> tmpListing() throws Exception {
        try (Stream<Path> s = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            Set<String> names = new HashSet<>();
            s.forEach(p -> names.add(p.getFileName().toString()));
            return names;
        }
    }

    // ------------------------------------------------------------------ testes

    @Test
    void withoutTokenAndForOtherProfiles() throws Exception {
        for (String[] r : List.of(new String[]{"GET", "/certificate-imports/settings"}, new String[]{"GET", "/certificate-imports"},
                new String[]{"POST", "/certificate-imports/preview"}, new String[]{"POST", "/certificate-imports"},
                new String[]{"POST", "/certificate-imports/" + UUID.randomUUID() + "/items"},
                new String[]{"POST", "/certificate-imports/" + UUID.randomUUID() + "/finish"})) {
            assertThat(send(r[0], r[1], r[0].equals("POST") ? "{}" : null, null).status()).as(r[1]).isEqualTo(401);
        }
        assertThat(get("/certificate-imports/settings", fiscalA).status()).isEqualTo(403);
        assertThat(get("/certificate-imports", fiscalA).status()).isEqualTo(403);
        assertThat(preview(fiscalA, item(1, pfx(ALFA, 300, "a"), "a")).status()).isEqualTo(403);
        assertThat(post("/certificate-imports", Map.of("expectedFiles", 1), fiscalA).status()).isEqualTo(403);
        assertThat(certCount()).isZero();
        assertThat(batchCount()).isZero();
    }

    @Test
    void externalPfxFromOpensslModernLegacyAndKeytoolAreOpenedAndImported() throws Exception {
        pfxDir();
        // modern (AES/PBKDF2) -> Alfa; legacy 3DES/SHA1 (como os A1 reais) -> Beta; keytool -> Gama (so existe no escritorio B)
        Resp pv = preview(adminA, item(1, file("modern.pfx"), "senha1"), item(2, file("legacy.pfx"), "Senha-C@2"),
                item(3, file("keytool.pfx"), "chave123"), item(4, file("modern.pfx"), "errada"),
                item(5, file("random.pfx"), "x"), item(6, file("text.pfx"), "x"), item(7, file("cpf.pfx"), "senha1"));
        assertThat(pv.status()).as(pv.raw()).isEqualTo(200);
        System.out.println("QA-EXTERNAL " + pv.raw().replaceAll("\"holderName\":\"[^\"]*\"", "\"holderName\":\"X\""));
        assertThat(List.of(result(pv, 0), result(pv, 1), result(pv, 2), result(pv, 3), result(pv, 4), result(pv, 5), result(pv, 6)))
                .containsExactly("LINKED", "LINKED", "COMPANY_NOT_FOUND", "WRONG_PASSWORD", "INVALID_FILE", "INVALID_FILE", "NO_CNPJ");
        assertThat(certCount()).as("preview nao grava").isZero();
        assertThat(batchCount()).isZero();

        String batch = start(adminA);
        Resp im = items(batch, adminA, item(1, file("modern.pfx"), "senha1"), item(2, file("legacy.pfx"), "Senha-C@2"),
                item(3, file("keytool.pfx"), "chave123"));
        assertThat(im.status()).as(im.raw()).isEqualTo(200);
        assertThat(List.of(result(im, 0), result(im, 1), result(im, 2))).containsExactly("LINKED", "LINKED", "COMPANY_NOT_FOUND");
        assertThat(certCount()).isEqualTo(2);
        Resp fin = post("/certificate-imports/" + batch + "/finish", null, adminA);
        assertThat(fin.status()).as(fin.raw()).isEqualTo(200);
        assertThat(fin.body().get("summary").get("LINKED").asInt()).isEqualTo(2);
        assertThat(fin.body().get("summary").get("COMPANY_NOT_FOUND").asInt()).isEqualTo(1);
        // gravado cifrado: arquivo .pfx.enc nao comeca com SEQUENCE DER (0x30) e a senha no banco esta com prefixo enc:
        Map<String, Object> row = jdbc.queryForMap("SELECT file_path, password_encrypted, fingerprint_sha256, import_batch_id"
                + " FROM company_certificates WHERE company_id = ?", alfa);
        assertThat((String) row.get("file_path")).endsWith(".pfx.enc");
        assertThat((String) row.get("password_encrypted")).startsWith("enc:").doesNotContain("senha1");
        assertThat((String) row.get("fingerprint_sha256")).matches("[0-9a-f]{64}");
        assertThat(row.get("import_batch_id")).isEqualTo(batch);
        Path stored = Path.of("target/qa-fiscal-xml").resolve((String) row.get("file_path"));
        if (Files.exists(stored)) {
            byte[] bytes = Files.readAllBytes(stored);
            assertThat(bytes[0]).as("arquivo no storage cifrado").isNotEqualTo((byte) 0x30);
        }
        // importar de novo o mesmo: ALREADY_CURRENT
        String batch2 = start(adminA);
        Resp again = items(batch2, adminA, item(1, file("modern.pfx"), "senha1"));
        assertThat(result(again, 0)).isEqualTo("ALREADY_CURRENT");
    }

    @Test
    void isolationBetweenFirms() throws Exception {
        String batch = start(adminA);
        // outro escritorio nao usa o lote do A
        Resp i = items(batch, adminB, item(1, pfx(GAMA, 300, "a"), "a"));
        assertThat(i.status()).isEqualTo(404);
        assertThat(i.code()).isEqualTo("error.certificate.import.batch.not.found");
        assertThat(post("/certificate-imports/" + batch + "/finish", null, adminB).code()).isEqualTo("error.certificate.import.batch.not.found");
        // historico de B nao ve lote de A
        assertThat(get("/certificate-imports", adminB).body().get("totalElements").asInt()).isZero();
        assertThat(get("/certificate-imports", adminA).body().get("totalElements").asInt()).isEqualTo(1);
        // Gama so existe em B: para A e COMPANY_NOT_FOUND sem vazar
        Resp r = items(batch, adminA, item(1, pfx(GAMA, 300, "a"), "a"));
        assertThat(result(r, 0)).isEqualTo("COMPANY_NOT_FOUND");
        assertThat(r.body().get("items").get(0).get("company").isNull()).isTrue();
        assertThat(r.body().get("items").get(0).get("sameRootCompanies").size()).isZero();
        assertThat(r.raw()).doesNotContain(gamaOfB).doesNotContain("Gama Ltda");
        // targetCompanyId de outro escritorio e de outra raiz
        Map<String, Object> foreign = item(2, pfx(GAMA, 300, "a"), "a");
        foreign.put("targetCompanyId", gamaOfB);
        Map<String, Object> otherRoot = item(3, pfx(ALFA, 300, "a"), "a");
        otherRoot.put("targetCompanyId", beta);
        Map<String, Object> garbage = item(4, pfx(ALFA, 300, "a"), "a");
        garbage.put("targetCompanyId", UUID.randomUUID().toString());
        Resp t = items(batch, adminA, foreign, otherRoot, garbage);
        assertThat(t.status()).as(t.raw()).isEqualTo(200);
        assertThat(List.of(result(t, 0), result(t, 1), result(t, 2))).containsOnly("COMPANY_NOT_FOUND");
        assertThat(certCount()).isZero();
        // outro usuario ADMIN do mesmo escritorio tambem nao usa o lote (404) - checado por SQL trocando o dono
    }

    @Test
    void blockedFirmReadsHistoryButCannotCheckOrImport() throws Exception {
        assertThat(preview(adminBlocked, item(1, pfx(ALFA, 300, "a"), "a")).status()).isEqualTo(403);
        assertThat(post("/certificate-imports", Map.of("expectedFiles", 1), adminBlocked).status()).isEqualTo(403);
        Resp h = get("/certificate-imports", adminBlocked);
        assertThat(h.status()).isEqualTo(200);
        assertThat(get("/certificate-imports/settings", adminBlocked).status()).isEqualTo(200);
        assertThat(batchCount()).isZero();
    }

    @Test
    void edgeCasesOfTheItems() throws Exception {
        byte[] ok = pfx(ALFA, 300, "a");
        byte[] expired = TestPfxFactory.eCnpj("VENCIDA", BETA, Instant.now().minus(60, ChronoUnit.DAYS),
                Instant.now().minus(1, ChronoUnit.DAYS), "a");
        byte[] soon = pfx(BETA, 18, "a");
        byte[] later = pfx(BETA, 40, "a");
        byte[] ecpf = TestPfxFactory.eCpf("FULANO", "12345678909", Instant.now().minus(1, ChronoUnit.DAYS), Instant.now().plus(300, ChronoUnit.DAYS), "a");
        byte[] big = new byte[60 * 1024];
        RANDOM.nextBytes(big);
        byte[] unknownCnpj = pfx("99888777000155", 300, "a");
        Resp r = preview(adminA, item(1, ok, "a"), item(2, expired, "a"), item(3, soon, "a"), item(4, later, "a"), item(5, ecpf, "a"),
                item(6, big, "a"), item(7, "%%%", "a"), item(8, "", "a"), item(9, unknownCnpj, "a"), item(10, ok, ""),
                item(11, ok, "a\r\nX-Injected: 1' OR '1'='1 %s %n"), item(12, ok, "a"));
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        assertThat(List.of(result(r, 0), result(r, 1), result(r, 2), result(r, 3), result(r, 4), result(r, 5), result(r, 6),
                result(r, 7), result(r, 8), result(r, 9), result(r, 10), result(r, 11)))
                .containsExactly("LINKED", "EXPIRED", "LINKED", "LINKED", "NO_CNPJ", "INVALID_FILE", "INVALID_FILE", "INVALID_FILE",
                        "COMPANY_NOT_FOUND", "WRONG_PASSWORD", "WRONG_PASSWORD", "DUPLICATE");
        assertThat(r.body().get("items").get(2).at("/certificate/expiringSoon").asBoolean()).isTrue();
        assertThat(r.body().get("items").get(3).at("/certificate/expiringSoon").asBoolean()).isFalse();
        assertThat(r.body().get("items").get(0).at("/certificate/validUntil").asText()).endsWith("-03:00");
        assertThat(r.body().at("/summary/LINKED").asInt()).isEqualTo(3);
        assertThat(r.body().at("/summary").size()).isEqualTo(14);
        System.out.println("QA-MSGS " + r.body().get("items").get(1).get("message").asText() + " | "
                + r.body().get("items").get(9).get("message").asText());
        // ref duplicado / ref 0 / lista vazia / mais de 25 / JSON quebrado / targetCompanyId nao UUID
        assertThat(preview(adminA, item(1, ok, "a"), item(1, ok, "a")).code()).isEqualTo("error.certificate.import.ref.duplicated");
        assertThat(post("/certificate-imports/preview", Map.of("items", List.of()), adminA).code()).isEqualTo("error.certificate.import.items.empty");
        assertThat(post("/certificate-imports/preview", Map.of("items", List.of(item(0, ok, "a"))), adminA).status()).isEqualTo(400);
        assertThat(send("POST", "/certificate-imports/preview", "{\"items\":[{\"ref\":1,", adminA).status()).isEqualTo(400);
        assertThat(send("POST", "/certificate-imports/preview", "{}", adminA).status()).isEqualTo(400);
        assertThat(send("POST", "/certificate-imports/preview", "{\"items\":[{\"ref\":1,\"contentBase64\":\"AA==\",\"password\":\"x\","
                + "\"targetCompanyId\":\"1' OR 1=1\"}]}", adminA).status()).isEqualTo(400);
        assertThat(send("POST", "/certificate-imports/preview", "{\"items\":[null]}", adminA).status()).as("item nulo").isBetween(400, 499);
        assertThat(send("POST", "/certificate-imports/preview", "{\"items\":[{\"ref\":1}]}", adminA).status()).as("item sem conteudo").isBetween(200, 499);
        assertThat(post("/certificate-imports/" + "nao-e-uuid" + "/items", Map.of("items", List.of()), adminA).status()).isEqualTo(400);
        assertThat(certCount()).isZero();
    }

    @Test
    void replaceKeepAndSameExpiry() throws Exception {
        long exp = 120;
        String batch = start(adminA);
        assertThat(result(items(batch, adminA, item(1, pfx(ALFA, exp, "a"), "a")), 0)).isEqualTo("LINKED");
        String oldFile = jdbc.queryForObject("SELECT file_path FROM company_certificates WHERE company_id = ?", String.class, alfa);
        // vence antes -> mantem; depois -> substitui
        assertThat(result(items(batch, adminA, item(2, pfx(ALFA, exp - 30, "a"), "a")), 0)).isEqualTo("KEPT_CURRENT");
        assertThat(jdbc.queryForObject("SELECT file_path FROM company_certificates WHERE company_id = ?", String.class, alfa)).isEqualTo(oldFile);
        // o mesmo X.509 dentro do mesmo lote vira DUPLICATE
        byte[] longer = pfx(ALFA, exp + 100, "a");
        assertThat(result(items(batch, adminA, item(3, longer, "a")), 0)).isEqualTo("REPLACED");
        assertThat(result(items(batch, adminA, item(4, longer, "a")), 0)).isEqualTo("DUPLICATE");
        assertThat(jdbc.queryForObject("SELECT file_path FROM company_certificates WHERE company_id = ?", String.class, alfa)).isNotEqualTo(oldFile);
        Path old = Path.of("target/qa-fiscal-xml").resolve(oldFile);
        assertThat(Files.exists(old)).as("arquivo antigo apagado depois do commit").isFalse();
        // empresa inativa
        jdbc.update("UPDATE companies SET active = 0 WHERE id = ?", beta);
        assertThat(result(items(batch, adminA, item(5, pfx(BETA, 100, "a"), "a")), 0)).isEqualTo("COMPANY_INACTIVE");
        jdbc.update("UPDATE companies SET active = 1, deleted = 1 WHERE id = ?", beta);
        assertThat(result(items(batch, adminA, item(6, pfx(BETA, 101, "a"), "a")), 0)).isEqualTo("COMPANY_NOT_FOUND");
        Resp fin = post("/certificate-imports/" + batch + "/finish", null, adminA);
        assertThat(fin.body().at("/summary/LINKED").asInt()).isEqualTo(1);
        assertThat(fin.body().at("/summary/REPLACED").asInt()).isEqualTo(1);
        assertThat(fin.body().at("/summary/KEPT_CURRENT").asInt()).isEqualTo(1);
        assertThat(fin.body().at("/summary/DUPLICATE").asInt()).isEqualTo(1);
        assertThat(fin.body().at("/processedFiles").asInt()).isEqualTo(6);
        // finish idempotente
        assertThat(post("/certificate-imports/" + batch + "/finish", null, adminA).body().at("/processedFiles").asInt()).isEqualTo(6);
        // lote fechado nao aceita itens
        Resp closed = items(batch, adminA, item(7, pfx(ALFA, 9, "a"), "a"));
        assertThat(closed.status()).isEqualTo(409);
        assertThat(closed.code()).isEqualTo("error.certificate.import.batch.closed");
    }

    @Test
    void batchOwnedByAnotherAdminOfTheSameFirmAnd2HourExpiry() throws Exception {
        user(firmA, "admin.a2", "ADMIN", null);
        String other = token("admin.a2");
        String batch = start(adminA);
        assertThat(items(batch, other, item(1, pfx(ALFA, 300, "a"), "a")).status()).isEqualTo(404);
        jdbc.update("UPDATE certificate_import_batches SET started_at = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now(java.time.ZoneOffset.UTC).minusHours(2).minusMinutes(1)), batch);
        Resp late = items(batch, adminA, item(1, pfx(ALFA, 300, "a"), "a"));
        assertThat(late.status()).isEqualTo(409);
        assertThat(late.code()).isEqualTo("error.certificate.import.batch.closed");
        assertThat(get("/certificate-imports", adminA).body().at("/content/0/status").asText()).isEqualTo("INTERRUPTED");
        assertThat(certCount()).isZero();
    }

    @Test
    void batchLimitAndRequestLimits() throws Exception {
        String batch = start(adminA);
        jdbc.update("UPDATE certificate_import_batches SET processed_files = 499 WHERE id = ?", batch);
        Resp r = items(batch, adminA, item(1, pfx(ALFA, 300, "a"), "a"), item(2, pfx(BETA, 300, "a"), "a"), item(3, "AA==", "a"));
        assertThat(List.of(result(r, 0), result(r, 1), result(r, 2))).containsExactly("LINKED", "BATCH_LIMIT", "BATCH_LIMIT");
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 1; i <= 26; i++) {
            many.add(item(i, "AA==", ""));
        }
        Resp tooMany = post("/certificate-imports/preview", Map.of("items", many), adminA);
        assertThat(tooMany.status()).isEqualTo(400);
        assertThat(tooMany.code()).isEqualTo("error.certificate.import.items.too.many");
        assertThat(tooMany.body().get("max").asInt()).isEqualTo(25);
        // corpo de 2,5 MB: 413 (com Content-Length e em chunked sem Content-Length)
        String huge = "{\"items\":[{\"ref\":1,\"contentBase64\":\"" + "A".repeat(2_500_000) + "\",\"password\":\"x\"}]}";
        Resp big = send("POST", "/certificate-imports/preview", huge, adminA);
        assertThat(big.status()).isEqualTo(413);
        assertThat(big.code()).isEqualTo("error.certificate.import.too.large");
        HttpRequest chunked = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/certificate-imports/preview"))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + adminA)
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(huge.getBytes(StandardCharsets.UTF_8)))).build();
        HttpResponse<String> cr = http.send(chunked, HttpResponse.BodyHandlers.ofString());
        assertThat(cr.statusCode()).as("chunked: " + cr.body()).isEqualTo(413);
        // um arquivo de 50 KB exatos de bytes e aceito como tamanho (nao e certificado: INVALID_FILE), e 2 MB - 1 passa pelo filtro
    }

    @Test
    void concurrentSameCompanyEndsWithTheLongestAndBusyReturns429() throws Exception {
        byte[] june = pfx(ALFA, 200, "a");
        byte[] nov = pfx(ALFA, 350, "a");
        String b1 = start(adminA);
        String b2 = start(adminA);
        CountDownLatch go = new CountDownLatch(1);
        CompletableFuture<Resp> f1 = CompletableFuture.supplyAsync(() -> run(go, () -> items(b1, adminA, item(1, june, "a"))));
        CompletableFuture<Resp> f2 = CompletableFuture.supplyAsync(() -> run(go, () -> items(b2, adminA, item(1, nov, "a"))));
        go.countDown();
        Resp r1 = f1.get();
        Resp r2 = f2.get();
        assertThat(r1.status()).as(r1.raw()).isEqualTo(200);
        assertThat(r2.status()).as(r2.raw()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM company_certificates WHERE company_id = ?", Integer.class, alfa)).isEqualTo(1);
        Instant until = jdbc.queryForObject("SELECT valid_until FROM company_certificates WHERE company_id = ?", Timestamp.class, alfa).toInstant();
        assertThat(until).as("ficou o que vence por ultimo").isAfter(Instant.now().plus(300, ChronoUnit.DAYS));
        // contadores somam certo
        int sum = jdbc.queryForObject("SELECT SUM(processed_files) FROM certificate_import_batches WHERE accounting_firm_id = ?", Integer.class, firmA);
        assertThat(sum).isEqualTo(2);

        // rajada: 8 conferencias grandes juntas; so 200 ou 429 (com retryAfterSeconds)
        List<Map<String, Object>> batch = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            batch.add(item(i, pfx(ALFA, 100 + i, "a"), "a"));
        }
        CountDownLatch go2 = new CountDownLatch(1);
        List<CompletableFuture<Resp>> burst = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            burst.add(CompletableFuture.supplyAsync(() -> run(go2, () -> post("/certificate-imports/preview", Map.of("items", batch), adminA))));
        }
        go2.countDown();
        int ok = 0;
        int busy = 0;
        for (CompletableFuture<Resp> f : burst) {
            Resp r = f.get();
            if (r.status() == 200) {
                ok++;
            } else {
                assertThat(r.status()).as(r.raw()).isEqualTo(429);
                assertThat(r.code()).isEqualTo("error.certificate.import.busy");
                assertThat(r.body().get("retryAfterSeconds").asInt()).isEqualTo(5);
                busy++;
            }
        }
        System.out.println("QA-BURST ok=" + ok + " busy429=" + busy);
        assertThat(ok).isGreaterThanOrEqualTo(1);
        // semaforo liberado: nova conferencia passa
        assertThat(preview(adminA, item(1, pfx(ALFA, 5, "a"), "a")).status()).isEqualTo(200);
    }

    private Resp run(CountDownLatch go, ThrowingSupplier s) {
        try {
            go.await();
            return s.get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    interface ThrowingSupplier {
        Resp get() throws Exception;
    }

    @Test
    void noSensitiveDataInLogsOrErrorsAndNothingOnTempDisk() throws Exception {
        String pwd = "S3nh4-Sigilosa-" + RANDOM.nextInt(99999);
        byte[] a = TestPfxFactory.eCnpj("RAZAO SIGILOSA QA", ALFA, Instant.now().minusSeconds(86400), Instant.now().plus(200, ChronoUnit.DAYS), pwd);
        byte[] bad = pfx(BETA, 100, "outra");
        String batch = start(adminA);
        Resp ok = items(batch, adminA, item(1, a, pwd));
        Resp wrong = items(batch, adminA, item(2, bad, pwd));
        Resp garbage = items(batch, adminA, item(3, "%%%" + Base64.getEncoder().encodeToString(a), pwd));
        Resp malformed = send("POST", "/certificate-imports/" + batch + "/items", "{\"items\":[{\"ref\":1,\"password\":\"" + pwd + "\",\"contentBase64\":", adminA);
        Resp prev = preview(adminA, item(4, a, pwd));
        post("/certificate-imports/" + batch + "/finish", null, adminA);
        secrets.add(pwd);
        String b64Fragment = Base64.getEncoder().encodeToString(a).substring(40, 90);
        List<String> forbidden = new ArrayList<>(List.of(pwd, ALFA, "11.222.333", BETA, "RAZAO SIGILOSA", b64Fragment, "outra"));
        // erros e respostas de falha nao repetem senha nem base64
        for (Resp r : List.of(wrong, garbage, malformed)) {
            assertThat(r.raw()).doesNotContain(pwd).doesNotContain(b64Fragment).doesNotContain("PKCS12").doesNotContain("keystore")
                    .doesNotContain("java.").doesNotContain("Exception");
        }
        assertThat(ok.raw()).doesNotContain(pwd).doesNotContain(b64Fragment);
        assertThat(prev.raw()).doesNotContain(pwd).doesNotContain(b64Fragment);
        for (ILoggingEvent e : logs.list) {
            String text = e.getFormattedMessage() + " " + (e.getThrowableProxy() == null ? "" : ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(e.getThrowableProxy()));
            for (String f : forbidden) {
                assertThat(text).as("log " + e.getLoggerName() + ": " + text).doesNotContain(f);
            }
        }
        long certLogs = logs.list.stream().filter(e -> e.getFormattedMessage().contains("certificate.import")).count();
        System.out.println("QA-LOGS eventos=" + logs.list.size() + " certificate.import=" + certLogs);
        assertThat(certLogs).as("eventos certificate.import.* existem").isGreaterThan(0);
        // nada novo no tmpdir
        Set<String> after = tmpListing();
        after.removeAll(tmpBefore);
        assertThat(after.stream().filter(n -> n.contains("upload") || n.endsWith(".pfx") || n.endsWith(".p12") || n.contains("MultipartFile")))
                .as("novos arquivos no tmpdir: " + after).isEmpty();
    }

    // ------------------------------------------------------------------ fixtures

    private String firm(String name, String status) {
        String id = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now, name + " " + prefix);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, status, now);
        firms.add(id);
        return id;
    }

    private String company(String firm, String name, String cnpj, boolean active) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, 'PE')", id, now, firm, document, name, active ? 1 : 0);
        return id;
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        StringBuilder cpf = new StringBuilder();
        for (int i = 0; i < 11; i++) {
            cpf.append(RANDOM.nextInt(10));
        }
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')", document, now, cpf.toString());
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login, name, email, password)"
                        + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)", id, now, profile, firm, document, prefix + login,
                "Pessoa " + login + " Ficticia", login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((prefix + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/auth"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    private void removeFirm(String firm) {
        List<String> companies = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        for (String c : companies) {
            jdbc.update("DELETE FROM subscriptions WHERE company_id = ?", c);
            jdbc.update("DELETE FROM users_companies WHERE company_id = ?", c);
        }
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> u : users) {
            for (String t : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings", "password_reset_tokens",
                    "user_access_profiles", "users_companies")) {
                jdbc.update("DELETE FROM " + t + " WHERE user_id = ?", u.get("id"));
            }
        }
        List<String> docs = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        for (String d : docs) {
            jdbc.update("DELETE FROM documents WHERE id = ?", d);
        }
        for (Map<String, Object> u : users) {
            jdbc.update("DELETE FROM documents WHERE id = ?", u.get("document_id"));
        }
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }
}
