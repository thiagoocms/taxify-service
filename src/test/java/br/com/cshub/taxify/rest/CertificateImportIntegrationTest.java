package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import br.com.cshub.taxify.support.TestPfxFactory;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The bulk import of A1 certificates end to end (spec 2026-12-02-importacao-certificados-a1-em-lote): contract, check
 * without writing, link / replace / keep, batch counters and history, isolation between firms, blocked firm, limits,
 * a failure of the storage in the middle of a block, concurrency on one company and the logs. Certificates are generated
 * in memory ({@link TestPfxFactory}); CNPJs are fictitious with valid check digits; the XML storage stays under target/.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.certificate-import.enabled=true",
        "taxify.certificate.import.allow-without-encryption-key=true", // with the key present it must still encrypt
        "taxify.secrets.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="})
class CertificateImportIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0);
    private static final String PASSWORD = "teste123";
    private static final String ALFA = ReformItSupport.cnpj("11222333", "0001");
    private static final String ALFA_BRANCH = ReformItSupport.cnpj("11222333", "0002");
    private static final String BETA = ReformItSupport.cnpj("77888999", "0001");
    private static final String GAMA = ReformItSupport.cnpj("44555666", "0001");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @MockitoSpyBean
    private FiscalXmlFileStorage storage;
    @MockitoSpyBean
    private br.com.cshub.taxify.service.certificate.CertificateImportItemWriter writer;

    private ReformItSupport it;
    private String adminA;
    private String adminB;
    private String fiscalA;
    private String blockedAdmin;
    private String firmA;
    private String alfa;
    private String beta;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itci");
        it.assumeLocalDatabase();
        firmA = it.firm("Escritório Alfa", "ACTIVE");
        String firmB = it.firm("Escritório Beta", "ACTIVE");
        String blocked = it.firm("Escritório Bloqueado", "BLOCKED");
        it.user(firmA, "adminA", "ADMIN", null);
        it.user(firmA, "fiscalA", "EMPLOYEE", "FISCAL");
        it.user(firmB, "adminB", "ADMIN", null);
        it.user(blocked, "adminX", "ADMIN", null);
        alfa = it.company(firmA, "Alfa Matriz Ltda", ALFA, "SIMPLES_NACIONAL");
        beta = it.company(firmA, "Beta Ltda", BETA, "SIMPLES_NACIONAL");
        it.company(firmB, "Gama Ltda", GAMA, "SIMPLES_NACIONAL");
        adminA = it.token("adminA");
        adminB = it.token("adminB");
        fiscalA = it.token("fiscalA");
        blockedAdmin = it.token("adminX");
        reset(storage);
    }

    @AfterEach
    void tearDown() {
        for (String firm : it.firms) {
            jdbc.update("DELETE cc FROM company_certificates cc JOIN companies c ON c.id = cc.company_id WHERE c.accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM certificate_import_batches WHERE accounting_firm_id = ?", firm);
        }
        it.removeAll();
    }

    // ------------------------------------------------------------------ helpers

    private static byte[] pfx(String cnpj, int months, String password) {
        Instant until = Instant.now().plus(months * 30L, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        return TestPfxFactory.eCnpj("EMPRESA FICTICIA " + cnpj, cnpj, Instant.now().minus(30, ChronoUnit.DAYS), until, password);
    }

    private static Map<String, Object> item(int ref, byte[] pfx, String password) {
        return Map.of("ref", ref, "contentBase64", Base64.getEncoder().encodeToString(pfx), "password", password);
    }

    private MvcResult postJson(String path, Object body, String token) throws Exception {
        return it.call(post(BASE + "/certificate-imports" + path).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)), token);
    }

    private String startBatch(int expected, String token) throws Exception {
        MvcResult result = postJson("", Map.of("expectedFiles", expected), token);
        assertThat(status(result)).isEqualTo(201);
        return it.body(result).get("batchId").asText();
    }

    @SafeVarargs
    private JsonNode importItems(String batch, String token, Map<String, Object>... items) throws Exception {
        MvcResult result = postJson("/" + batch + "/items", Map.of("items", List.of(items)), token);
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return it.body(result);
    }

    @SafeVarargs
    private JsonNode preview(String token, Map<String, Object>... items) throws Exception {
        MvcResult result = postJson("/preview", Map.of("items", List.of(items)), token);
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return it.body(result);
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private int certificates() {
        return count("SELECT COUNT(*) FROM company_certificates cc JOIN companies c ON c.id = cc.company_id WHERE c.accounting_firm_id = ?", firmA);
    }

    private int batches() {
        return count("SELECT COUNT(*) FROM certificate_import_batches WHERE accounting_firm_id = ?", firmA);
    }

    // ------------------------------------------------------------------ contract and access

    @Test
    void settingsAnswerForTheAdminWithTheLimits() throws Exception {
        JsonNode settings = it.ok(get(BASE + "/certificate-imports/settings"), adminA);

        assertThat(settings.get("enabled").asBoolean()).isTrue();
        assertThat(settings.get("encryptionConfigured").asBoolean()).isTrue();
        assertThat(settings.get("maxFilesPerRequest").asInt()).isEqualTo(25);
        assertThat(settings.get("maxFilesPerBatch").asInt()).isEqualTo(500);
        assertThat(settings.get("maxFileSizeBytes").asInt()).isEqualTo(51200);
        assertThat(settings.get("expiringWarningDays").asInt()).isEqualTo(30);
    }

    @Test
    void ca02_aFiscalUserIsRefusedOnEveryRoute() throws Exception {
        assertThat(status(it.call(get(BASE + "/certificate-imports/settings"), fiscalA))).isEqualTo(403);
        assertThat(status(postJson("/preview", Map.of("items", List.of()), fiscalA))).isEqualTo(403);
        assertThat(status(it.call(get(BASE + "/certificate-imports"), fiscalA))).isEqualTo(403);
    }

    @Test
    @SuppressWarnings("unchecked")
    void ct32_limitsOfTheRequest() throws Exception {
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 1; i <= 26; i++) {
            many.add(Map.of("ref", i, "contentBase64", "AAAA", "password", ""));
        }
        MvcResult tooMany = postJson("/preview", Map.of("items", many), adminA);
        assertThat(status(tooMany)).isEqualTo(400);
        assertThat(it.code(tooMany)).isEqualTo("error.certificate.import.items.too.many");
        assertThat(it.body(tooMany).get("max").asInt()).isEqualTo(25);

        MvcResult empty = postJson("/preview", Map.of("items", List.of()), adminA);
        assertThat(it.code(empty)).isEqualTo("error.certificate.import.items.empty");

        MvcResult repeated = postJson("/preview", Map.of("items", List.of(Map.of("ref", 3, "contentBase64", "AAAA", "password", ""),
                Map.of("ref", 3, "contentBase64", "AAAA", "password", ""))), adminA);
        assertThat(it.code(repeated)).isEqualTo("error.certificate.import.ref.duplicated");
        assertThat(it.body(repeated).get("ref").asInt()).isEqualTo(3);

        byte[] huge = new byte[2_600_000];
        MvcResult large = it.call(post(BASE + "/certificate-imports/preview").contentType(MediaType.APPLICATION_JSON).content(huge), adminA);
        assertThat(status(large)).isEqualTo(413);
        assertThat(it.code(large)).isEqualTo("error.certificate.import.too.large");
        assertThat(it.body(large).get("maxBytes").asInt()).isEqualTo(2 * 1024 * 1024);
    }

    // ------------------------------------------------------------------ check without writing

    @Test
    void ct37_theCheckWritesNothing() throws Exception {
        JsonNode result = preview(adminA, item(1, pfx(ALFA, 12, PASSWORD), PASSWORD), item(2, pfx(BETA, 12, PASSWORD), PASSWORD),
                item(3, pfx(ALFA, 6, "outra"), "errada"));

        assertThat(result.get("items").get(0).get("result").asText()).isEqualTo("LINKED");
        assertThat(result.get("items").get(0).get("company").get("id").asText()).isEqualTo(alfa);
        assertThat(result.get("items").get(0).get("current").get("source").asText()).isEqualTo("NONE");
        assertThat(result.get("items").get(2).get("result").asText()).isEqualTo("WRONG_PASSWORD");
        assertThat(result.get("items").get(2).get("certificate").isNull()).isTrue();
        assertThat(result.get("summary").get("LINKED").asInt()).isEqualTo(2);
        assertThat(result.get("summary").size()).isEqualTo(14);
        assertThat(certificates()).isZero();
        assertThat(batches()).isZero();
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.never()).storeCertificate(any(), any(), anyString());
    }

    // ------------------------------------------------------------------ import

    @Test
    void ct01_ct02_ct03_linkReplaceAndKeep() throws Exception {
        String batch = startBatch(3, adminA);

        JsonNode first = importItems(batch, adminA, item(1, pfx(ALFA, 12, PASSWORD), PASSWORD));
        assertThat(first.get("items").get(0).get("result").asText()).isEqualTo("LINKED");
        Map<String, Object> row = jdbc.queryForMap("SELECT file_path, fingerprint_sha256, import_batch_id, password_encrypted FROM company_certificates WHERE company_id = ?", alfa);
        assertThat(row.get("fingerprint_sha256").toString()).matches("[0-9a-f]{64}");
        assertThat(row.get("import_batch_id")).hasToString(batch);
        assertThat(row.get("file_path").toString()).endsWith(".pfx.enc");
        assertThat(row.get("password_encrypted").toString()).startsWith("enc:").doesNotContain(PASSWORD);
        String oldPath = row.get("file_path").toString();
        assertThat(storage.read(oldPath)).isNotEmpty();

        JsonNode second = importItems(batch, adminA, item(2, pfx(ALFA, 18, PASSWORD), PASSWORD));
        assertThat(second.get("items").get(0).get("result").asText()).isEqualTo("REPLACED");
        assertThat(second.get("items").get(0).get("current").get("source").asText()).isEqualTo("OWN");
        assertThat(storage.read(jdbc.queryForObject("SELECT file_path FROM company_certificates WHERE company_id = ?", String.class, alfa))).isNotEmpty();
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> storage.read(oldPath))).isInstanceOf(IOException.class);

        JsonNode third = importItems(batch, adminA, item(3, pfx(ALFA, 6, PASSWORD), PASSWORD));
        assertThat(third.get("items").get(0).get("result").asText()).isEqualTo("KEPT_CURRENT");
        assertThat(third.get("items").get(0).get("message").asText()).contains("/");

        JsonNode finished = it.ok(post(BASE + "/certificate-imports/" + batch + "/finish"), adminA);
        assertThat(finished.get("status").asText()).isEqualTo("FINISHED");
        assertThat(finished.get("processedFiles").asInt()).isEqualTo(3);
        assertThat(finished.get("summary").get("LINKED").asInt()).isEqualTo(1);
        assertThat(finished.get("summary").get("REPLACED").asInt()).isEqualTo(1);
        assertThat(finished.get("summary").get("KEPT_CURRENT").asInt()).isEqualTo(1);
        assertThat(it.ok(post(BASE + "/certificate-imports/" + batch + "/finish"), adminA).get("finishedAt").asText())
                .isEqualTo(finished.get("finishedAt").asText());

        JsonNode history = it.ok(get(BASE + "/certificate-imports"), adminA);
        assertThat(history.get("totalElements").asInt()).isEqualTo(1);
        assertThat(history.get("page").asInt()).isZero();
        assertThat(history.get("content").get(0).get("batchId").asText()).isEqualTo(batch);
        assertThat(history.get("content").get(0).get("userName").asText()).contains("adminA");
        assertThat(history.get("content").get(0).get("startedAt").asText()).endsWith("-03:00");
    }

    @Test
    void ct11_ct16_ct17_ct08_ct10_resultsOfTheOtherRows() throws Exception {
        byte[] alfaPfx = pfx(ALFA, 12, PASSWORD);
        byte[] expired = TestPfxFactory.eCnpj("EXPIRADA", BETA, Instant.now().minus(60, ChronoUnit.DAYS), Instant.now().minus(1, ChronoUnit.DAYS), PASSWORD);
        byte[] ecpf = TestPfxFactory.eCpf("FULANO EXEMPLO", "12345678909", Instant.now().minus(1, ChronoUnit.DAYS), Instant.now().plus(100, ChronoUnit.DAYS), PASSWORD);
        String batch = startBatch(8, adminA);

        JsonNode first = importItems(batch, adminA, item(1, alfaPfx, PASSWORD), item(2, expired, PASSWORD), item(3, ecpf, PASSWORD),
                Map.of("ref", 4, "contentBase64", "%%%", "password", ""),
                Map.of("ref", 5, "contentBase64", Base64.getEncoder().encodeToString(new byte[2048]), "password", ""),
                item(6, new byte[60 * 1024], ""));
        List<String> results = new ArrayList<>();
        first.get("items").forEach(node -> results.add(node.get("result").asText()));
        assertThat(results).containsExactly("LINKED", "EXPIRED", "NO_CNPJ", "INVALID_FILE", "INVALID_FILE", "INVALID_FILE");
        assertThat(first.get("items").get(2).get("certificate").get("cnpj").isNull()).isTrue();

        JsonNode second = importItems(batch, adminA, item(7, alfaPfx, PASSWORD));
        assertThat(second.get("items").get(0).get("result").asText()).isEqualTo("DUPLICATE");
        assertThat(count("SELECT COUNT(*) FROM certificate_import_batches WHERE id = ? AND processed_files = 7 AND duplicate = 1 AND invalid_file = 3", batch)).isEqualTo(1);
    }

    @Test
    void ct23_ct24_ct26_ct19_matchingAndIsolation() throws Exception {
        jdbc.update("UPDATE companies SET active = 0 WHERE id = ?", beta);
        String branch = it.company(firmA, "Alfa Filial", ALFA_BRANCH, "SIMPLES_NACIONAL");
        jdbc.update("UPDATE companies SET deleted = 1 WHERE id = ?", alfa);

        JsonNode result = preview(adminA, item(1, pfx(ALFA, 12, PASSWORD), PASSWORD), item(2, pfx(BETA, 12, PASSWORD), PASSWORD),
                item(3, pfx(GAMA, 12, PASSWORD), PASSWORD), item(4, pfx(ALFA_BRANCH, 12, PASSWORD), PASSWORD));

        JsonNode notFound = result.get("items").get(0);
        assertThat(notFound.get("result").asText()).isEqualTo("COMPANY_NOT_FOUND");
        assertThat(notFound.get("company").isNull()).isTrue();
        assertThat(notFound.get("sameRootCompanies").get(0).get("id").asText()).isEqualTo(branch);
        assertThat(result.get("items").get(1).get("result").asText()).isEqualTo("COMPANY_INACTIVE");
        JsonNode gama = result.get("items").get(2);
        assertThat(gama.get("result").asText()).isEqualTo("COMPANY_NOT_FOUND");
        assertThat(gama.get("sameRootCompanies").size()).isZero();
        assertThat(result.get("items").get(3).get("result").asText()).isEqualTo("LINKED");
        assertThat(result.get("items").get(3).get("company").get("id").asText()).isEqualTo(branch);

        // the branch is chosen as the destination of the head office certificate (CT-23)
        String batch = startBatch(1, adminA);
        Map<String, Object> target = new java.util.HashMap<>(item(1, pfx(ALFA, 12, PASSWORD), PASSWORD));
        target.put("targetCompanyId", branch);
        JsonNode imported = importItems(batch, adminA, target);
        assertThat(imported.get("items").get(0).get("result").asText()).isEqualTo("LINKED");
        assertThat(count("SELECT COUNT(*) FROM company_certificates WHERE company_id = ?", branch)).isEqualTo(1);
    }

    @Test
    void ct21_ct22_aTargetOfAnotherFirmOrRootIsNotFound() throws Exception {
        String foreign = jdbc.queryForObject("SELECT c.id FROM companies c JOIN documents d ON d.id = c.document_id WHERE d.number = ?", String.class, GAMA);
        Map<String, Object> ofAnotherFirm = new java.util.HashMap<>(item(1, pfx(ALFA, 12, PASSWORD), PASSWORD));
        ofAnotherFirm.put("targetCompanyId", foreign);
        Map<String, Object> ofAnotherRoot = new java.util.HashMap<>(item(2, pfx(ALFA, 12, PASSWORD), PASSWORD));
        ofAnotherRoot.put("targetCompanyId", beta);

        JsonNode result = preview(adminA, ofAnotherFirm, ofAnotherRoot);

        assertThat(result.get("items").get(0).get("result").asText()).isEqualTo("COMPANY_NOT_FOUND");
        assertThat(result.get("items").get(1).get("result").asText()).isEqualTo("COMPANY_NOT_FOUND");
    }

    @Test
    void ct20_ct35_theBatchOfAnotherFirmAndABlockedFirm() throws Exception {
        String batch = startBatch(1, adminA);

        MvcResult items = postJson("/" + batch + "/items", Map.of("items", List.of(item(1, pfx(ALFA, 12, PASSWORD), PASSWORD))), adminB);
        assertThat(status(items)).isEqualTo(404);
        assertThat(it.code(items)).isEqualTo("error.certificate.import.batch.not.found");
        assertThat(status(it.call(post(BASE + "/certificate-imports/" + batch + "/finish"), adminB))).isEqualTo(404);
        assertThat(it.ok(get(BASE + "/certificate-imports"), adminB).get("totalElements").asInt()).isZero();

        MvcResult blockedPreview = postJson("/preview", Map.of("items", List.of(item(1, pfx(ALFA, 12, PASSWORD), PASSWORD))), blockedAdmin);
        assertThat(status(blockedPreview)).isEqualTo(403);
        assertThat(it.code(blockedPreview)).isEqualTo("error.firm.access.blocked");
        assertThat(status(postJson("", Map.of("expectedFiles", 1), blockedAdmin))).isEqualTo(403);
        assertThat(status(it.call(get(BASE + "/certificate-imports"), blockedAdmin))).isEqualTo(200);
    }

    @Test
    void ca19_ct34_aBatchOpenForMoreThanTwoHoursTakesNoMoreItems() throws Exception {
        String batch = startBatch(1, adminA);
        jdbc.update("UPDATE certificate_import_batches SET started_at = ? WHERE id = ?", LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(121), batch);

        MvcResult late = postJson("/" + batch + "/items", Map.of("items", List.of(item(1, pfx(ALFA, 12, PASSWORD), PASSWORD))), adminA);

        assertThat(status(late)).isEqualTo(409);
        assertThat(it.code(late)).isEqualTo("error.certificate.import.batch.closed");
        assertThat(it.body(late).get("batchId").asText()).isEqualTo(batch);
        assertThat(it.ok(get(BASE + "/certificate-imports"), adminA).get("content").get(0).get("status").asText()).isEqualTo("INTERRUPTED");
    }

    @Test
    void ct33_theBatchLimitIsRespected() throws Exception {
        String batch = startBatch(500, adminA);
        jdbc.update("UPDATE certificate_import_batches SET processed_files = 499 WHERE id = ?", batch);

        JsonNode result = importItems(batch, adminA, item(1, pfx(ALFA, 12, PASSWORD), PASSWORD), item(2, pfx(BETA, 12, PASSWORD), PASSWORD),
                item(3, pfx(GAMA, 12, PASSWORD), PASSWORD));

        assertThat(result.get("items").get(0).get("result").asText()).isEqualTo("LINKED");
        assertThat(result.get("items").get(1).get("result").asText()).isEqualTo("BATCH_LIMIT");
        assertThat(result.get("items").get(2).get("result").asText()).isEqualTo("BATCH_LIMIT");
        assertThat(certificates()).isEqualTo(1);
        assertThat(count("SELECT processed_files FROM certificate_import_batches WHERE id = ?", batch)).isEqualTo(500);
    }


    /**
     * CI-RN-12 with open-in-view on: the second item of the block must read what another ADMIN stored after the first item
     * read the company's certificate - not the copy the request's EntityManager would have kept.
     */
    @Test
    void ci_rn_12_theCertificateIsReadAgainAfterTheLockEvenWithOpenInView() throws Exception {
        importItems(startBatch(1, adminA), adminA, item(1, pfx(ALFA, 3, PASSWORD), PASSWORD));
        java.util.concurrent.atomic.AtomicInteger locks = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(call -> {
            if (locks.incrementAndGet() == 2) {
                // another ADMIN stores a certificate that expires much later, between the two items
                jdbc.update("UPDATE company_certificates SET valid_until = ?, fingerprint_sha256 = ? WHERE company_id = ?",
                        LocalDateTime.now().plusMonths(36), "f".repeat(64), alfa);
            }
            return call.callRealMethod();
        }).when(writer).apply(any(), any(), any(), any(), any(), any(), any());

        JsonNode result = importItems(startBatch(2, adminA), adminA, item(1, pfx(ALFA, 1, PASSWORD), PASSWORD),
                item(2, pfx(ALFA, 12, PASSWORD), PASSWORD));

        assertThat(result.get("items").get(0).get("result").asText()).isEqualTo("KEPT_CURRENT");
        assertThat(result.get("items").get(1).get("result").asText()).as("the stale copy would say REPLACED").isEqualTo("KEPT_CURRENT");
    }

    // ------------------------------------------------------------------ failures

    @Test
    void ct29_aStorageFailureOnlyLosesThatFile() throws Exception {
        String gamaOfFirm = it.company(firmA, "Delta Ltda", ReformItSupport.cnpj("55666777", "0001"), "SIMPLES_NACIONAL");
        byte[] first = pfx(ALFA, 12, PASSWORD);
        byte[] second = pfx(BETA, 12, PASSWORD);
        byte[] third = pfx(ReformItSupport.cnpj("55666777", "0001"), 12, PASSWORD);
        doThrow(new IOException("falha simulada")).when(storage).storeCertificate(eq(java.util.UUID.fromString(beta)), any(), anyString());
        String batch = startBatch(3, adminA);

        JsonNode result = importItems(batch, adminA, item(1, first, PASSWORD), item(2, second, PASSWORD), item(3, third, PASSWORD));

        assertThat(result.get("items").get(0).get("result").asText()).isEqualTo("LINKED");
        assertThat(result.get("items").get(1).get("result").asText()).isEqualTo("ERROR");
        assertThat(result.get("items").get(2).get("result").asText()).isEqualTo("LINKED");
        assertThat(count("SELECT COUNT(*) FROM company_certificates WHERE company_id IN (?, ?, ?)", alfa, beta, gamaOfFirm)).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM certificate_import_batches WHERE id = ? AND linked = 2 AND error = 1 AND processed_files = 3", batch)).isEqualTo(1);
    }

    @Test
    void ct28_twoImportsOfTheSameCompanyKeepTheOneThatExpiresLast() throws Exception {
        for (int round = 0; round < 4; round++) {
            jdbc.update("DELETE FROM company_certificates WHERE company_id = ?", alfa);
            byte[] sooner = pfx(ALFA, 6, PASSWORD);
            byte[] later = pfx(ALFA, 12, PASSWORD);
            String batchOne = startBatch(1, adminA);
            String batchTwo = startBatch(1, adminA);
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            Future<JsonNode> one = pool.submit(() -> {
                go.await();
                return importItems(batchOne, adminA, item(1, sooner, PASSWORD));
            });
            Future<JsonNode> two = pool.submit(() -> {
                go.await();
                return importItems(batchTwo, adminA, item(1, later, PASSWORD));
            });
            go.countDown();
            String resultOne = one.get().get("items").get(0).get("result").asText();
            String resultTwo = two.get().get("items").get(0).get("result").asText();
            pool.shutdown();

            assertThat(List.of(resultOne, resultTwo)).as("round " + round).doesNotContain("ERROR");
            assertThat(resultTwo).isIn("LINKED", "REPLACED");
            assertThat(count("SELECT COUNT(*) FROM company_certificates WHERE company_id = ?", alfa)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT import_batch_id FROM company_certificates WHERE company_id = ?", String.class, alfa)).isEqualTo(batchTwo);
        }
    }

    @Test
    void ct40_twoBlocksOfTheSameBatchAddUp() throws Exception {
        String batch = startBatch(4, adminA);
        byte[] blockOne = pfx(ALFA, 12, PASSWORD);
        byte[] blockTwo = pfx(BETA, 12, PASSWORD);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<JsonNode> one = pool.submit(() -> {
            go.await();
            return importItems(batch, adminA, item(1, blockOne, PASSWORD), Map.of("ref", 2, "contentBase64", "%%%", "password", ""));
        });
        Future<JsonNode> two = pool.submit(() -> {
            go.await();
            return importItems(batch, adminA, item(1, blockTwo, PASSWORD));
        });
        go.countDown();
        one.get();
        two.get();
        pool.shutdown();

        assertThat(count("SELECT COUNT(*) FROM certificate_import_batches WHERE id = ? AND processed_files = 3 AND linked = 2 AND invalid_file = 1", batch)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ secrets

    @Test
    void ct38_ct39_nothingSensitiveInTheLogsAndNothingOnTheTemporaryDirectory() throws Exception {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        root.addAppender(logs);
        String secret = "S3nh4-Muito-Secreta";
        byte[] good = pfx(ALFA, 12, secret);
        String base64 = Base64.getEncoder().encodeToString(good);
        java.util.Set<String> before = tempEntries();
        try {
            String batch = startBatch(3, adminA);
            importItems(batch, adminA, item(1, good, secret), item(2, pfx(BETA, 12, secret), "errada"),
                    Map.of("ref", 3, "contentBase64", "%%%", "password", secret));
            postJson("/preview", "{ not json " + secret, adminA);
            it.ok(post(BASE + "/certificate-imports/" + batch + "/finish"), adminA);
        } finally {
            root.detachAppender(logs);
        }

        String all = String.join("\n", logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(all).doesNotContain(secret).doesNotContain("errada").doesNotContain(ALFA).doesNotContain(BETA)
                .doesNotContain("EMPRESA FICTICIA").doesNotContain(base64.substring(0, 40)).doesNotContain("password=");
        assertThat(logs.list.stream().filter(e -> e.getThrowableProxy() != null)
                .map(e -> e.getThrowableProxy().getMessage()).toList()).noneMatch(m -> m != null && m.contains(secret));
        assertThat(all).contains("certificate.import.items");
        java.util.Set<String> created = tempEntries();
        created.removeAll(before);
        assertThat(created).noneMatch(name -> name.contains(".pfx") || name.toLowerCase().contains("upload"));
    }

    private static java.util.Set<String> tempEntries() throws IOException {
        try (Stream<Path> entries = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return new java.util.HashSet<>(entries.map(path -> path.getFileName().toString()).toList());
        } catch (IOException e) {
            return new java.util.HashSet<>();
        }
    }

    @SuppressWarnings("unused")
    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
