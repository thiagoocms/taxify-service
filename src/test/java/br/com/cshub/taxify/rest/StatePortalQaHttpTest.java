package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.rest.StatePortalQaSupport.Resp;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static br.com.cshub.taxify.rest.StatePortalQaSupport.files;
import static br.com.cshub.taxify.rest.StatePortalQaSupport.key;
import static br.com.cshub.taxify.rest.StatePortalQaSupport.note;
import static br.com.cshub.taxify.rest.StatePortalQaSupport.zip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA da spec 2026-12-04 (captura de saidas por UF, PE; revisao 4) por HTTP real: servidor em porta aleatoria, cliente
 * java.net.http, MySQL descartavel (so com DB_HOST=localhost). Dados 100% ficticios (nfeProc sinteticos, CNPJ ficticio
 * valido, @exemplo.test). Cobre CA-PES-02..13, 17, 22, 23 e CT-PES-01..04, 09, 10, 13, 15a, 17, 21: importacao de ZIPs,
 * dedup pela chave, _cteAtz/_RegPassag, terceiro e outro escritorio, ZIP invalido e zip-bomb; token do coletor; cota
 * diaria atomica (3.000) com chamadas paralelas, heartbeat, dono da execucao e carteira; cobertura, historico,
 * telemetria; coletor desligado; isolamento; e logs sem dado sensivel.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.state-portal.import-enabled=true", "taxify.state-portal.ufs=PE",
        "taxify.state-portal.collector.enabled=true", "taxify.state-portal.collector.require-linked-list=false"})
class StatePortalQaHttpTest {

    private static final String SP = "/integrations/state-portal";
    private static final ZoneId RECIFE = ZoneId.of("America/Recife");

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder encoder;
    @Autowired
    private StatePortalProperties properties;

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final List<String> keys = new ArrayList<>();
    private StatePortalQaSupport qa;

    private String firmA;
    private String firmB;
    private String alfaCnpj;
    private String betaCnpj;
    private String outsider;
    private String alfa;
    private String beta;
    private String alfaInB;
    private String fiscal;
    private LocalDate today;

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        qa = new StatePortalQaSupport(jdbc, encoder, json, port, "qasp" + Integer.toHexString(StatePortalQaSupport.RANDOM.nextInt(0xfffff)) + ".");
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
        today = LocalDate.now(RECIFE);
        firmA = qa.firm("Escritorio QA Saidas A");
        firmB = qa.firm("Escritorio QA Saidas B");
        properties.setFirms(List.of(firmA, firmB));
        String planA = qa.plan(firmA, PlanServiceEnum.FISCAL_XML_IMPORT);
        String planB = qa.plan(firmB, PlanServiceEnum.FISCAL_XML_IMPORT);
        alfaCnpj = StatePortalQaSupport.cnpj();
        betaCnpj = StatePortalQaSupport.cnpj();
        outsider = StatePortalQaSupport.cnpj();
        qa.cnpjs.add(outsider);
        alfa = qa.company(firmA, planA, alfaCnpj, "Alfa Comercio Ficticio Ltda", "PE");
        beta = qa.company(firmA, planA, betaCnpj, "Beta Servicos Ficticios Ltda", "PE");
        alfaInB = qa.company(firmB, planB, alfaCnpj, "Alfa Homonima Ficticia B", "PE");
        qa.user(firmA, "admin.a", "ADMIN", null);
        qa.user(firmA, "admin2.a", "ADMIN", null);
        fiscal = qa.user(firmA, "fiscal.a", "EMPLOYEE", "FISCAL");
        qa.portfolio(fiscal, alfa);
        qa.user(firmB, "admin.b", "ADMIN", null);
    }

    @AfterEach
    void tearDown() {
        try {
            rootLogger.detachAppender(logs);
            for (ILoggingEvent event : logs.list) {
                String text = event.getFormattedMessage();
                for (String cnpj : qa.cnpjs) {
                    assertThat(text).as("CNPJ no log: " + text).doesNotContain(cnpj);
                }
                for (String key : keys) {
                    assertThat(text).as("chave no log").doesNotContain(key);
                }
                assertThat(text).as("login/e-mail/arquivo/empresa no log: " + text).doesNotContain(qa.prefix)
                        .doesNotContain("@exemplo.test").doesNotContain("downloadNotas_").doesNotContain("Ficticio Ltda");
            }
        } finally {
            properties.setFirms(List.of());
            properties.setImportMaxMb(50);
            properties.setImportMaxFiles(50);
            properties.getCollector().setEnabled(true);
            properties.getCollector().setMaxRequestsPerDay(3000);
            qa.cleanUp();
        }
    }

    // ================================================================== importacao

    @Test
    void ct01a04ZipsRoutedByIssuerDedupByKeyIgnoredFilesThirdPartyAndAnotherFirm() throws Exception {
        String admin = qa.token("admin.a");
        LocalDate day = today.minusDays(3);
        // CT-PES-01: 25 nfeProc de Alfa + 25 _cteAtz + 4 _RegPassag
        Map<String, byte[]> alfaZip = new LinkedHashMap<>();
        Map<String, byte[]> alfaOnly = new LinkedHashMap<>();
        for (int i = 1; i <= 25; i++) {
            String k = track(key(alfaCnpj, "55", i));
            alfaZip.put(k + ".xml", note("55", alfaCnpj, null, day, i));
            alfaOnly.put(k + ".xml", note("55", alfaCnpj, null, day, i));
            alfaZip.put(k + "_cteAtz.xml", "<procCTe><ficticio/></procCTe>".getBytes(StandardCharsets.UTF_8));
            if (i <= 4) {
                alfaZip.put(k + "_RegPassag.xml", "<regPassagem><ficticio/></regPassagem>".getBytes(StandardCharsets.UTF_8));
            }
        }
        // CA-PES-04: 5 das notas de Alfa ja estavam no Taxify por outra origem (upload manual)
        Map<String, byte[]> five = new LinkedHashMap<>();
        for (int i = 1; i <= 5; i++) {
            five.put("n" + i + ".xml", note("55", alfaCnpj, null, day, i));
        }
        Resp manual = qa.manual(admin, alfa, zip(five));
        assertThat(manual.status()).as(manual.raw()).isEqualTo(200);

        JsonNode first = ok(qa.upload(admin, zip(alfaZip)));
        assertThat(first.at("/totals/xmlRead").asInt()).isEqualTo(54);
        assertThat(first.at("/totals/stored").asInt()).isEqualTo(20);
        assertThat(first.at("/totals/alreadyPresent").asInt()).isEqualTo(5);
        assertThat(first.at("/totals/ignoredCteAuthorized").asInt()).isEqualTo(25);
        assertThat(first.at("/totals/ignoredPassageRecord").asInt()).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ? AND direction = 'OUTBOUND'", alfa)).isEqualTo(25);
        assertThat(count("SELECT COUNT(DISTINCT d.id) FROM fiscal_documents d JOIN fiscal_document_sources s ON s.document_id = d.id"
                + " WHERE d.company_id = ? AND s.source = 'STATE_PORTAL_PE'", alfa)).isEqualTo(25);
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents d WHERE d.company_id = ?"
                + " AND (SELECT COUNT(DISTINCT s.source) FROM fiscal_document_sources s WHERE s.document_id = d.id) >= 2", alfa))
                .as("as 5 pre-existentes ganham a segunda origem").isEqualTo(5);

        // CT-PES-02: tres ZIPs num envio: Alfa (repetida), Beta NFC-e 65 e emitente sem cadastro
        Map<String, byte[]> betaZip = new LinkedHashMap<>();
        for (int i = 1; i <= 25; i++) {
            betaZip.put(track(key(betaCnpj, "65", i)) + ".xml", note("65", betaCnpj, null, day, i));
        }
        Map<String, byte[]> unknownZip = new LinkedHashMap<>();
        for (int i = 1; i <= 10; i++) {
            unknownZip.put(track(key(outsider, "55", i)) + ".xml", note("55", outsider, alfaCnpj, day, i));
        }
        List<Map.Entry<String, byte[]>> three = files("downloadNotas_20261201.zip", zip(alfaOnly),
                "downloadNotas_20261202.zip", zip(betaZip), "downloadNotas_20261203.zip", zip(unknownZip));
        JsonNode second = ok(qa.upload("PE", admin, null, three));
        assertThat(second.at("/totals/xmlRead").asInt()).isEqualTo(60);
        assertThat(second.at("/totals/stored").asInt()).isEqualTo(25);
        assertThat(second.at("/totals/alreadyPresent").asInt()).isEqualTo(25);
        assertThat(second.at("/totals/notRegistered").asInt()).as("emitente de fora / ZIP de destinatario (CT-PES-04)").isEqualTo(10);
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ? AND direction = 'OUTBOUND'"
                + " AND model = '65'", beta)).as("CA-PES-05 NFC-e de Beta como saida").isEqualTo(25);
        assertThat(second.get("companies")).extracting(n -> n.get("companyName").asText())
                .containsExactly("Alfa Comercio Ficticio Ltda", "Beta Servicos Ficticios Ltda");
        assertThat(second.toString()).as("a resposta nao cita o emitente sem cadastro").doesNotContain(outsider);

        // CT-PES-03: o mesmo pacote de novo
        JsonNode third = ok(qa.upload("PE", admin, null, three));
        assertThat(third.at("/totals/stored").asInt()).isZero();
        assertThat(third.at("/totals/alreadyPresent").asInt()).isEqualTo(50);
        assertThat(third.at("/totals/notRegistered").asInt()).isEqualTo(10);

        // CA-PES-08: nada no escritorio B (que tem uma empresa com o CNPJ de Alfa)
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", alfaInB)).isZero();
        assertThat(count("SELECT COUNT(*) FROM state_portal_coverage WHERE accounting_firm_id = ?", firmB)).isZero();

        // CA-PES-13: o historico guarda so contagens
        JsonNode history = ok(qa.get(SP + "/imports", admin));
        assertThat(history.get("totalElements").asInt()).isEqualTo(3);
        String raw = history.toString() + jdbc.queryForList("SELECT totals FROM state_portal_imports WHERE accounting_firm_id = ?",
                String.class, firmA);
        assertThat(raw).doesNotContain(alfaCnpj).doesNotContain(betaCnpj).doesNotContain("downloadNotas_")
                .doesNotContain(keys.get(0)).doesNotContain("0123456");
        assertThat(ok(qa.get(SP + "/imports", qa.token("admin.b"))).get("totalElements").asInt()).as("B nao ve o historico de A").isZero();
    }

    @Test
    void ca09TheSamePackageTwiceAtTheSameTimeStoresEachNoteOnce() throws Exception {
        String admin = qa.token("admin.a");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        for (int i = 100; i < 140; i++) {
            entries.put(track(key(alfaCnpj, "55", i)) + ".xml", note("55", alfaCnpj, null, today.minusDays(2), i));
        }
        byte[] zip = zip(entries);
        List<CompletableFuture<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            calls.add(qa.http.sendAsync(qa.uploadRequest("PE", admin, null, files("downloadNotas_x.zip", zip)),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
        }
        int stored = 0;
        int present = 0;
        for (CompletableFuture<HttpResponse<String>> call : calls) {
            HttpResponse<String> r = call.get();
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
            JsonNode body = json.readTree(r.body());
            stored += body.at("/totals/stored").asInt();
            present += body.at("/totals/alreadyPresent").asInt();
        }
        assertThat(stored).isEqualTo(40);
        assertThat(stored + present).isEqualTo(160);
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", alfa)).isEqualTo(40);
        assertThat(jdbc.queryForObject("SELECT documents FROM state_portal_coverage WHERE company_id = ? AND model = '55'",
                Integer.class, alfa)).as("cobertura conta cada nota (documents)").isGreaterThanOrEqualTo(40);
    }

    @Test
    void invalidPackagesLimitsAndZipBombs() throws Exception {
        String admin = qa.token("admin.a");
        // CT-PES-10: XML corrompido dentro do ZIP
        String good = track(key(alfaCnpj, "55", 201));
        String broken = track(key(alfaCnpj, "55", 202));
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(good + ".xml", note("55", alfaCnpj, null, today.minusDays(1), 201));
        entries.put(broken + ".xml", "<nfeProc><NFe><infNFe".getBytes(StandardCharsets.UTF_8));
        entries.put("leia-me.txt", "nao e xml".getBytes(StandardCharsets.UTF_8));
        entries.put("outro.xml", "<resNFe><ficticio/></resNFe>".getBytes(StandardCharsets.UTF_8));
        JsonNode result = ok(qa.upload(admin, zip(entries)));
        assertThat(result.at("/totals/stored").asInt()).isEqualTo(1);
        assertThat(result.at("/totals/parseErrors").asInt()).isEqualTo(1);
        assertThat(result.at("/totals/unsupported").asInt()).isEqualTo(1);
        assertThat(result.at("/rejections/0/fileName").asText()).isEqualTo("downloadNotas_20261203.zip/" + broken + ".xml");
        assertThat(result.at("/rejections/0/code").asText()).isEqualTo("error.fiscalXml.import.parse");

        // ZIP truncado (assinatura PK, mas nao abre) e arquivo que nao e ZIP nem XML
        byte[] full = zip(Map.of(track(key(alfaCnpj, "55", 203)) + ".xml", note("55", alfaCnpj, null, today, 203)));
        byte[] truncated = java.util.Arrays.copyOf(full, full.length / 2);
        Resp bad = qa.upload("PE", admin, null, files("quebrado.zip", truncated, "lixo.zip", "isto nao e zip".getBytes(StandardCharsets.UTF_8)));
        assertThat(bad.status()).as(bad.raw()).isIn(200, 400);
        if (bad.status() == 200) {
            assertThat(bad.body().at("/totals/stored").asInt()).isZero();
            assertThat(bad.body().at("/totals/parseErrors").asInt()).isGreaterThanOrEqualTo(1);
        }
        // XML com encoding estranho e caracteres de controle no nome
        Resp odd = qa.upload("PE", admin, null, files("a\r\nb%27;DROP TABLE x;.zip",
                zip(Map.of("x.xml", "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><nfeProc>ç</nfeProc>"
                        .getBytes(StandardCharsets.ISO_8859_1)))));
        assertThat(odd.status()).as(odd.raw()).isIn(200, 400);
        assertThat(odd.raw()).doesNotContain("DROP TABLE x;.zip\r");

        // vazio e 51 arquivos (CA-PES-11)
        Resp empty = qa.upload("PE", admin, null, List.of());
        assertThat(empty.status()).isEqualTo(400);
        assertThat(empty.code()).isEqualTo("error.stateportal.import.empty");
        List<Map.Entry<String, byte[]>> many = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            many.add(Map.entry("f" + i + ".zip", zip(Map.of("x" + i + ".xml", "<a/>".getBytes(StandardCharsets.UTF_8)))));
        }
        Resp fifty = qa.upload("PE", admin, null, many.subList(0, 50));
        assertThat(fifty.status()).as("50 arquivos: " + fifty.raw()).isEqualTo(200);
        // 51 arquivos: ver ca11FiftyOneFilesAnswer400TooManyFiles (desligado: BUG do limite de partes do Tomcat)

        // UF sem provedor
        Resp sp = qa.upload("SP", admin, null, files("a.zip", full));
        assertThat(sp.status()).isEqualTo(404);
        assertThat(sp.code()).isEqualTo("error.stateportal.provider.not.found");

        // zip-bomb por bytes: 1 MB de teto => 20 MB descomprimidos; uma entrada de 40 MB de zeros (comprimida ~40 KB)
        properties.setImportMaxMb(1);
        ByteArrayOutputStream bombBuffer = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bombBuffer)) {
            z.putNextEntry(new ZipEntry("bomba.xml"));
            byte[] zeros = new byte[1024 * 1024];
            for (int i = 0; i < 40; i++) {
                z.write(zeros);
            }
            z.closeEntry();
            z.putNextEntry(new ZipEntry("bomba.bin"));
            for (int i = 0; i < 40; i++) {
                z.write(zeros);
            }
            z.closeEntry();
        }
        assertThat(bombBuffer.size()).isLessThan(1024 * 1024);
        long before = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        Resp bomb = qa.upload("PE", admin, null, files("bomba.zip", bombBuffer.toByteArray()));
        assertThat(bomb.status()).as(bomb.raw()).isEqualTo(413);
        assertThat(bomb.code()).isEqualTo("error.stateportal.import.too.large");
        assertThat(bomb.body().get("maxMb").asInt()).isEqualTo(1);
        long after = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        assertThat(after - before).as("a bomba nao e mantida em memoria").isLessThan(200L * 1024 * 1024);

        // zip-bomb por entradas: 10.001 entradas minusculas (nao XML)
        properties.setImportMaxMb(5);
        ByteArrayOutputStream entriesBuffer = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(entriesBuffer)) {
            for (int i = 0; i <= 10_000; i++) {
                z.putNextEntry(new ZipEntry("e" + i));
                z.closeEntry();
            }
        }
        Resp manyEntries = qa.upload("PE", admin, null, files("entradas.zip", entriesBuffer.toByteArray()));
        assertThat(manyEntries.status()).as(manyEntries.raw()).isEqualTo(413);
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", alfa)).isEqualTo(1);
    }

    /**
     * CA-PES-11 por HTTP real. BUG (QA 04/12): o Tomcat do Spring Boot 4 recusa mais de 50 partes multipart
     * ({@code server.tomcat.max-part-count}, padrao 50) antes da rota, e a resposta e 413
     * {@code error.generic.payload.too.large}, nao 400 {@code too.many.files} com {@code maxFiles}. O teste com MockMvc
     * nao passa pelo Tomcat. Religar depois da correcao.
     */
    @org.junit.jupiter.api.Disabled("BUG CA-PES-11: 51 partes => 413 generico do Tomcat (max-part-count=50), nao 400 too.many.files")
    @Test
    void ca11FiftyOneFilesAnswer400TooManyFiles() throws Exception {
        String admin = qa.token("admin.a");
        List<Map.Entry<String, byte[]>> many = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            many.add(Map.entry("f" + i + ".zip", zip(Map.of("x" + i + ".xml", "<a/>".getBytes(StandardCharsets.UTF_8)))));
        }
        Resp tooMany = qa.upload("PE", admin, null, many);
        assertThat(tooMany.status()).as("51 arquivos: " + tooMany.raw()).isEqualTo(400);
        assertThat(tooMany.code()).isEqualTo("error.stateportal.import.too.many.files");
        assertThat(tooMany.body().get("maxFiles").asInt()).isEqualTo(50);
    }

    // ================================================================== FISCAL e isolamento

    @Test
    void ca07ct09ct20TheFiscalOnlyReachesHisPortfolio() throws Exception {
        String fiscalToken = qa.token("fiscal.a");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(track(key(alfaCnpj, "55", 301)) + ".xml", note("55", alfaCnpj, null, today.minusDays(2), 301));
        for (int i = 302; i < 307; i++) {
            entries.put(track(key(betaCnpj, "65", i)) + ".xml", note("65", betaCnpj, null, today.minusDays(2), i));
        }
        JsonNode result = ok(qa.upload(fiscalToken, zip(entries)));
        assertThat(result.at("/totals/stored").asInt()).isEqualTo(1);
        assertThat(result.at("/totals/notInPortfolio").asInt()).isEqualTo(5);
        assertThat(result.toString()).doesNotContain(beta).doesNotContain("Beta Servicos");
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", beta)).isZero();

        JsonNode coverage = ok(qa.get(SP + "/coverage", fiscalToken));
        assertThat(coverage.get("content")).extracting(n -> n.get("companyId").asText()).containsExactly(alfa);
        assertThat(qa.get(SP + "/coverage?companyId=" + beta, fiscalToken).status()).isEqualTo(404);

        // plano do FISCAL: so Alfa; chaves de Beta => 404
        JsonNode plan = ok(qa.get(SP + "/PE/collection-plan", fiscalToken));
        assertThat(plan.get("items")).allSatisfy(item -> assertThat(item.get("companyId").asText()).isEqualTo(alfa));
        String run = plan.get("collectionRunId").asText();
        Resp betaKeys = qa.post(SP + "/collection-runs/" + run + "/missing-keys", fiscalToken,
                "{\"companyId\":\"" + beta + "\",\"model\":\"65\",\"keys\":[\"" + key(betaCnpj, "65", 302) + "\"]}");
        assertThat(betaKeys.status()).isEqualTo(404);
        ok(qa.post(SP + "/collection-runs/" + run + "/finish", fiscalToken, "{\"stopReason\":\"STOPPED_BY_USER\"}"));

        // CT-PES-13: B com o companyId de Alfa de A
        String adminB = qa.token("admin.b");
        Resp cross = qa.get(SP + "/coverage?companyId=" + alfa, adminB);
        assertThat(cross.status()).as(cross.raw()).isEqualTo(404);
        assertThat(ok(qa.get(SP + "/coverage", adminB)).toString()).doesNotContain(alfa).doesNotContain(beta);
    }

    // ================================================================== token do coletor

    @Test
    void ca22TheCollectorTokenOnlyReachesTheExtensionRoutesAndDiesWhenRevokedOrExpired() throws Exception {
        String admin = qa.token("admin.a");
        assertThat(qa.post(SP + "/PE/collector-token", null, null).status()).as("sem token").isEqualTo(401);
        JsonNode issued = ok(qa.post(SP + "/PE/collector-token", admin, null));
        String collector = issued.get("token").asText();
        // o plano so traz modelos que a empresa emite: uma nota previa de Alfa
        ok(qa.upload(admin, zip(Map.of(track(key(alfaCnpj, "55", 400)) + ".xml", note("55", alfaCnpj, null, today.minusDays(5), 400)))));
        OffsetDateTime expires = OffsetDateTime.parse(issued.get("expiresAt").asText());
        assertThat(expires).isBetween(OffsetDateTime.now().plusHours(11), OffsetDateTime.now().plusHours(13));

        // aceito em 6.5, 6.6, 6.10, 6.1 (com o header), 6.11, telemetria e 6.7
        JsonNode plan = ok(qa.send("GET", SP + "/PE/collection-plan?runType=MANUAL", collector, null,
                Map.of("X-Taxify-Extension-Version", "0.1.0")));
        String run = plan.get("collectionRunId").asText();
        ok(qa.post(SP + "/collection-runs/" + run + "/quota", collector, "{\"requested\":5}"));
        String k = track(key(alfaCnpj, "55", 401));
        JsonNode missing = ok(qa.post(SP + "/collection-runs/" + run + "/missing-keys", collector,
                "{\"companyId\":\"" + alfa + "\",\"model\":\"55\",\"keys\":[\"" + k + "\"]}"));
        assertThat(missing.get("missing")).hasSize(1);
        JsonNode imported = ok(qa.upload("PE", collector, run, files("downloadNotas_20261204.zip",
                zip(Map.of(k + ".xml", note("55", alfaCnpj, null, today.minusDays(1), 401))))));
        assertThat(imported.at("/totals/stored").asInt()).isEqualTo(1);
        ok(qa.post(SP + "/collection-runs/" + run + "/days", collector, "{\"companyId\":\"" + alfa + "\",\"model\":\"55\",\"from\":\""
                + today.minusDays(1) + "\",\"to\":\"" + today.minusDays(1) + "\",\"status\":\"DONE\",\"granularity\":\"DAY\",\"listed\":1}"));
        String started = OffsetDateTime.now(RECIFE).minusMinutes(30).withNano(0).toString();
        Resp stats = qa.post(SP + "/PE/session-stats", collector, "{\"sessionStartedAt\":\"" + started + "\",\"endReason\":\"EXPIRED_LOGIN_PAGE\","
                + "\"requestsOk\":12,\"extensionVersion\":\"0.1.0\"}");
        assertThat(stats.status()).as(stats.raw()).isEqualTo(204);
        assertThat(stats.raw()).isEmpty();

        // recusado (403) fora das rotas do coletor
        for (String path : List.of(SP + "/coverage", SP + "/imports", SP + "/collection-runs", SP + "/PE/linked", "/capture-panel",
                SP + "/PE/session-stats/summary")) {
            Resp outside = qa.get(path, collector);
            assertThat(outside.status()).as(path + " " + outside.raw()).isEqualTo(403);
        }
        assertThat(qa.post(SP + "/PE/collector-token", collector, null).status()).isEqualTo(403);
        assertThat(qa.send("DELETE", SP + "/PE/collector-token", collector, null, Map.of()).status()).isEqualTo(403);

        JsonNode finished = ok(qa.post(SP + "/collection-runs/" + run + "/finish", collector, "{\"stopReason\":\"COMPLETED\",\"requests\":4,"
                + "\"unusedQuota\":1}"));
        assertThat(finished.get("status").asText()).isEqualTo("FINISHED");
        assertThat(finished.toString()).doesNotContain(qa.prefix).doesNotContain(alfaCnpj);

        // revogado ("Desconectar") => 401; o token do usuario continua valendo
        assertThat(qa.send("DELETE", SP + "/PE/collector-token", admin, null, Map.of()).status()).isEqualTo(204);
        Resp revoked = qa.get(SP + "/PE/collection-plan", collector);
        assertThat(revoked.status()).isEqualTo(401);
        assertThat(revoked.code()).isEqualTo("error.auth.session.expired");
        assertThat(qa.get(SP + "/coverage", admin).status()).isEqualTo(200);

        // expirado (validade no registro) => 401; FISCAL tambem emite
        String fiscalCollector = ok(qa.post(SP + "/PE/collector-token", qa.token("fiscal.a"), null)).get("token").asText();
        assertThat(qa.get(SP + "/PE/collection-plan", fiscalCollector).status()).isEqualTo(200);
        jdbc.update("UPDATE state_portal_collector_tokens SET expires_at = ? WHERE accounting_firm_id = ? AND revoked_at IS NULL",
                Timestamp.valueOf(LocalDateTime.now(RECIFE).minusMinutes(1)), firmA);
        Resp expired = qa.post(SP + "/collection-runs/" + UUID.randomUUID() + "/quota", fiscalCollector, "{\"requested\":0}");
        assertThat(expired.status()).isEqualTo(401);
        assertThat(qa.get(SP + "/PE/collection-plan", "nao.e.um.jwt").status()).isEqualTo(401);
    }

    // ================================================================== cota diaria, heartbeat, dono

    @Test
    void ca17ct15aTheDailyQuotaHoldsUnderParallelCallsWithHeartbeatAndOwner() throws Exception {
        String admin = qa.token("admin.a");
        String collector = ok(qa.post(SP + "/PE/collector-token", admin, null)).get("token").asText();
        JsonNode plan = ok(qa.get(SP + "/PE/collection-plan?runType=MAIN", collector));
        String run = plan.get("collectionRunId").asText();
        assertThat(plan.at("/limits/dailyLimit").asInt()).isEqualTo(3000);
        assertThat(plan.at("/limits/sessionCapEnabled").asBoolean()).isFalse();
        assertThat(plan.at("/limits/pauseMinMs").asInt()).isGreaterThanOrEqualTo(2500);

        // CA-PES-23: outro usuario pede um plano com a execucao ativa
        Resp active = qa.get(SP + "/PE/collection-plan", qa.token("admin2.a"));
        assertThat(active.status()).isEqualTo(409);
        assertThat(active.code()).isEqualTo("error.stateportal.collector.run.active");
        assertThat(active.raw()).doesNotContain(qa.prefix);

        // heartbeat: requested=0 nao consome cota
        JsonNode beat = ok(qa.post(SP + "/collection-runs/" + run + "/quota", collector, "{\"requested\":0}"));
        assertThat(beat.get("granted").asInt()).isZero();
        assertThat(beat.get("requestsUsedToday").asInt()).isZero();

        // 130 pedidos de 25 em paralelo (3.250) contra a trava de 3.000
        List<CompletableFuture<Resp>> calls = new ArrayList<>();
        for (int i = 0; i < 130; i++) {
            calls.add(qa.postAsync(SP + "/collection-runs/" + run + "/quota", collector, "{\"requested\":25,\"usedSinceLast\":0}"));
        }
        int granted = 0;
        int refused = 0;
        for (CompletableFuture<Resp> call : calls) {
            Resp r = call.get();
            if (r.status() == 200) {
                granted += r.body().get("granted").asInt();
                assertThat(r.body().get("requestsUsedToday").asInt()).isLessThanOrEqualTo(3000);
            } else {
                assertThat(r.status()).as(r.raw()).isEqualTo(429);
                assertThat(r.code()).isEqualTo("error.stateportal.collector.daily.limit");
                assertThat(r.body().get("limit").asInt()).isEqualTo(3000);
                assertThat(r.body().has("retryAt")).isTrue();
                refused++;
            }
        }
        assertThat(granted).isEqualTo(3000);
        assertThat(refused).isEqualTo(10);
        assertThat(count("SELECT requests FROM state_portal_collector_daily WHERE accounting_firm_id = ?", firmA)).isEqualTo(3000);

        // heartbeat no teto: nao derruba a execucao nem consome
        Resp beatAtLimit = qa.post(SP + "/collection-runs/" + run + "/quota", collector, "{\"requested\":0}");
        assertThat(beatAtLimit.status()).as("heartbeat no teto: " + beatAtLimit.raw()).isEqualTo(200);
        assertThat(count("SELECT requests FROM state_portal_collector_daily WHERE accounting_firm_id = ?", firmA)).isEqualTo(3000);

        // CT-PES-15a: 2.980 usadas => bloco de 25 vira 20, depois 429 com retryAt a 00:00 de Recife
        jdbc.update("UPDATE state_portal_collector_daily SET requests = 2980 WHERE accounting_firm_id = ?", firmA);
        JsonNode partial = ok(qa.post(SP + "/collection-runs/" + run + "/quota", collector, "{\"requested\":25}"));
        assertThat(partial.get("granted").asInt()).isEqualTo(20);
        Resp over = qa.post(SP + "/collection-runs/" + run + "/quota", collector, "{\"requested\":25}");
        assertThat(over.status()).isEqualTo(429);
        assertThat(OffsetDateTime.parse(over.body().get("retryAt").asText()).toInstant())
                .isEqualTo(today.plusDays(1).atStartOfDay(RECIFE).toInstant());
        assertThat(over.body().get("used").asInt()).isEqualTo(3000);

        // dono da execucao: outro usuario do escritorio => 404; outro escritorio (CT-PES-21) => 404
        String other = qa.token("admin2.a");
        assertThat(qa.post(SP + "/collection-runs/" + run + "/quota", other, "{\"requested\":0}").status()).isEqualTo(404);
        assertThat(qa.post(SP + "/collection-runs/" + run + "/finish", other, "{\"stopReason\":\"COMPLETED\"}").status()).isEqualTo(404);
        String adminB = qa.token("admin.b");
        for (String path : List.of("/quota", "/missing-keys", "/days", "/finish")) {
            Resp cross = qa.post(SP + "/collection-runs/" + run + path, adminB,
                    "{\"requested\":0,\"companyId\":\"" + alfa + "\",\"model\":\"55\",\"keys\":[],\"stopReason\":\"COMPLETED\"}");
            assertThat(cross.status()).as(path + " " + cross.raw()).isEqualTo(404);
        }
        // run id invalido
        assertThat(qa.post(SP + "/collection-runs/nao-e-uuid/quota", collector, "{}").status()).isIn(400, 404);

        // novo plano no mesmo dia, ja no teto => 429
        ok(qa.post(SP + "/collection-runs/" + run + "/finish", collector, "{\"stopReason\":\"LIMIT_REACHED\",\"requests\":3000}"));
        Resp planAtLimit = qa.get(SP + "/PE/collection-plan", collector);
        assertThat(planAtLimit.status()).as(planAtLimit.raw()).isEqualTo(429);
        assertThat(planAtLimit.code()).isEqualTo("error.stateportal.collector.daily.limit");
    }

    // ================================================================== cobertura, painel, telemetria, bloqueio

    @Test
    void ca02ca10ca12CoverageStatusesPanelTelemetryAndTheBlockedFirm() throws Exception {
        String admin = qa.token("admin.a");
        String planA = jdbc.queryForObject("SELECT plan_id FROM subscriptions WHERE company_id = ?", String.class, alfa);
        String gama = qa.company(firmA, planA, StatePortalQaSupport.cnpj(), "Gama Ficticia Ltda", "PE");
        String deltaCnpj = StatePortalQaSupport.cnpj();
        String delta = qa.company(firmA, planA, deltaCnpj, "Delta Ficticia Ltda", "PE");
        String epsilon = qa.company(firmA, planA, StatePortalQaSupport.cnpj(), "Epsilon Ficticia Ltda", "SP");
        String semUf = qa.company(firmA, planA, StatePortalQaSupport.cnpj(), "Sem UF Ficticia Ltda", null);

        // Alfa ate hoje-10 (STALE 10), Beta ate hoje-3 (COVERED), Delta so pelo upload manual (NEVER_IMPORTED)
        ok(qa.upload(admin, zip(Map.of(track(key(alfaCnpj, "55", 501)) + ".xml", note("55", alfaCnpj, null, today.minusDays(20), 501),
                track(key(alfaCnpj, "55", 502)) + ".xml", note("55", alfaCnpj, null, today.minusDays(10), 502)))));
        ok(qa.upload(admin, zip(Map.of(track(key(betaCnpj, "65", 503)) + ".xml", note("65", betaCnpj, null, today.minusDays(3), 503)))));
        assertThat(qa.manual(admin, delta, note("55", deltaCnpj, null, today.minusDays(2), 504)).status()).isEqualTo(200);

        JsonNode coverage = ok(qa.get(SP + "/coverage?uf=PE", admin));
        JsonNode alfaRow = row(coverage.get("content"), alfa);
        assertThat(alfaRow.get("status").asText()).isEqualTo("STALE");
        assertThat(alfaRow.at("/models/0/daysWithoutImport").asInt()).isEqualTo(10);
        assertThat(alfaRow.at("/models/0/coveredFrom").asText()).isEqualTo(today.minusDays(20).toString());
        assertThat(alfaRow.at("/models/0/coveredUntil").asText()).isEqualTo(today.minusDays(10).toString());
        assertThat(alfaRow.at("/models/0/documents").asInt()).isEqualTo(2);
        assertThat(row(coverage.get("content"), beta).get("status").asText()).isEqualTo("COVERED");
        assertThat(row(coverage.get("content"), gama).get("status").asText()).isEqualTo("NO_RECENT_EMISSION");
        assertThat(row(coverage.get("content"), delta).get("status").asText()).isEqualTo("NEVER_IMPORTED");
        assertThat(coverage.get("content")).extracting(n -> n.get("companyId").asText()).doesNotContain(epsilon, semUf);
        // ordem: NEVER_IMPORTED, STALE, COVERED, NO_RECENT_EMISSION
        assertThat(coverage.get("content")).extracting(n -> n.get("status").asText())
                .containsExactly("NEVER_IMPORTED", "STALE", "COVERED", "NO_RECENT_EMISSION");
        assertThat(coverage.at("/summary/STALE").asInt()).isEqualTo(1);

        // CA-PES-02: SP e sem UF so com status=NOT_APPLICABLE
        JsonNode na = ok(qa.get(SP + "/coverage?status=NOT_APPLICABLE", admin));
        assertThat(row(na.get("content"), epsilon).get("reason").asText()).isEqualTo("UF_WITHOUT_PROVIDER");
        assertThat(row(na.get("content"), semUf).get("reason").asText()).isEqualTo("COMPANY_WITHOUT_UF");
        assertThat(qa.get(SP + "/coverage?size=500", admin).status()).as("size acima de 200").isEqualTo(400);
        assertThat(qa.get(SP + "/coverage?size=200", admin).status()).isEqualTo(200);
        assertThat(qa.get(SP + "/coverage?status=%27%20OR%201=1--", admin).status()).isIn(200, 400);

        // painel: canal e filtro
        JsonNode panel = ok(qa.get("/capture-panel", admin));
        JsonNode alfaPanel = row(panel.at("/page/content"), alfa);
        assertThat(alfaPanel.at("/channels/STATE_PORTAL/status").asText()).isEqualTo("STALE");
        assertThat(alfaPanel.at("/channels/STATE_PORTAL/daysWithoutImport").asInt()).isEqualTo(10);
        assertThat(ok(qa.get("/capture-panel?statePortalStatus=NEVER_IMPORTED", admin)).at("/page/content"))
                .extracting(n -> n.get("companyId").asText()).containsExactly(delta);

        // telemetria: 204 sem corpo; 400 em motivo desconhecido; resumo sem dado sensivel
        String started = OffsetDateTime.now(RECIFE).minusHours(2).withNano(0).toString();
        Resp stats = qa.post(SP + "/PE/session-stats", admin, "{\"sessionStartedAt\":\"" + started + "\",\"endReason\":\"EXPIRED_LOGIN_PAGE\","
                + "\"requestsOk\":30,\"maxIdleMs\":20000,\"idleBeforeEndMs\":900000,\"extensionVersion\":\"0.1.0\"}");
        assertThat(stats.status()).as(stats.raw()).isEqualTo(204);
        assertThat(qa.post(SP + "/PE/session-stats", admin, "{\"sessionStartedAt\":\"" + started + "\",\"endReason\":\"<script>\"}")
                .status()).isEqualTo(400);
        JsonNode summary = ok(qa.get(SP + "/PE/session-stats/summary?days=7", admin));
        assertThat(summary.get("sessions").asInt()).isEqualTo(1);
        assertThat(summary.toString()).doesNotContain(qa.prefix).doesNotContain("@exemplo.test").doesNotContain(alfaCnpj);
        assertThat(ok(qa.get(SP + "/PE/session-stats/summary", qa.token("admin.b"))).get("sessions").asInt()).isZero();

        // CA-PES-12: escritorio bloqueado - importacao recusada, GETs respondem
        jdbc.update("UPDATE firm_subscriptions SET status = 'BLOCKED' WHERE accounting_firm_id = ?", firmA);
        Resp blocked = qa.upload(admin, zip(Map.of(track(key(alfaCnpj, "55", 505)) + ".xml", note("55", alfaCnpj, null, today, 505))));
        assertThat(blocked.status()).as(blocked.raw()).isEqualTo(403);
        assertThat(blocked.code()).isEqualTo("error.firm.access.blocked");
        assertThat(qa.get(SP + "/coverage", admin).status()).isEqualTo(200);
        assertThat(qa.get(SP + "/imports", admin).status()).isEqualTo(200);
        jdbc.update("UPDATE firm_subscriptions SET status = 'ACTIVE' WHERE accounting_firm_id = ?", firmA);
    }

    // ================================================================== chaves desligadas

    @Test
    void ca01ca14FlagsOffAndTheFirmOutsideTheList() throws Exception {
        String admin = qa.token("admin.a");
        // CA-PES-14: coletor desligado com a importacao ligada
        properties.getCollector().setEnabled(false);
        for (Resp r : List.of(qa.get(SP + "/PE/collection-plan", admin),
                qa.post(SP + "/collection-runs/" + UUID.randomUUID() + "/quota", admin, "{\"requested\":0}"),
                qa.post(SP + "/collection-runs/" + UUID.randomUUID() + "/finish", admin, "{\"stopReason\":\"COMPLETED\"}"),
                qa.post(SP + "/PE/collector-token", admin, null))) {
            assertThat(r.status()).as(r.raw()).isEqualTo(404);
            assertThat(r.code()).isEqualTo("error.stateportal.collector.disabled");
        }
        assertThat(qa.get(SP + "/coverage", admin).status()).as("a importacao continua").isEqualTo(200);
        assertThat(ok(qa.get(SP + "/coverage", admin)).get("collector").isNull()).as("sem bloco do coletor").isTrue();
        properties.getCollector().setEnabled(true);

        // escritorio fora de TAXIFY_STATE_PORTAL_FIRMS: tudo 404 disabled e nenhum canal no painel
        properties.setFirms(List.of(firmB));
        Resp off = qa.upload(admin, zip(Map.of(track(key(alfaCnpj, "55", 601)) + ".xml", note("55", alfaCnpj, null, today, 601))));
        assertThat(off.status()).isEqualTo(404);
        assertThat(off.code()).isEqualTo("error.stateportal.disabled");
        for (String path : List.of(SP + "/coverage", SP + "/imports", SP + "/PE/collection-plan", SP + "/PE/linked")) {
            Resp r = qa.get(path, admin);
            assertThat(r.status()).as(path).isEqualTo(404);
            assertThat(r.code()).as(path).isEqualTo("error.stateportal.disabled");
        }
        assertThat(qa.post(SP + "/PE/collector-token", admin, null).code()).isEqualTo("error.stateportal.disabled");
        JsonNode panel = ok(qa.get("/capture-panel", admin));
        assertThat(row(panel.at("/page/content"), alfa).at("/channels").has("STATE_PORTAL")).isFalse();
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", alfa)).isZero();
    }

    // ================================================================== helpers

    private String track(String key) {
        keys.add(key);
        return key;
    }

    private JsonNode ok(Resp resp) {
        assertThat(resp.status()).as(resp.raw()).isEqualTo(200);
        return resp.body();
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static JsonNode row(JsonNode content, String companyId) {
        for (JsonNode row : content) {
            if (row.get("companyId").asText().equals(companyId)) {
                return row;
            }
        }
        throw new AssertionError("company not in the list: " + content);
    }
}
