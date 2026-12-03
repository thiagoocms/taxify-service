package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.NfseAdnService;
import br.com.cshub.taxify.service.SefazCteDistService;
import br.com.cshub.taxify.service.SefazDistService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/**
 * QA da spec 2026-12-03 (Sincronizar agora em todas as fontes) por HTTP real: servidor em porta aleatoria, cliente
 * java.net.http, MySQL descartavel. As tres capturas (SEFAZ NF-e/CT-e, ADN) sao espionadas e NUNCA chamam o provedor: o
 * metodo capture e substituido (espera num trinco); a reserva (tryReserve/release) e a real, gravada no banco.
 * Cobre CA-SNA-01..09: chave desligada = corpo antigo, ligada = sources, WAITING sem chamada e sem mexer em
 * next_query_at, ALREADY_RUNNING, lease liberada no fim, NOT_APPLICABLE, 409, isolamento, escritorio bloqueado, 401/403,
 * cliques simultaneos e logs sem CNPJ/login. Dados ficticios; so roda com DB_HOST=localhost.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=qa.sna.csadmin",
        "taxify.platform.firm-id=" + SyncNowAllSourcesQaHttpTest.PLATFORM_FIRM,
        "taxify.capture-panel.platform-enabled=true", "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-",
        "sefaz.dist.ufs=PE", "sefaz.dist.enabled=true", "nfse.adn.enabled=true", "taxify.sefaz-cte.enabled=true"
})
class SyncNowAllSourcesQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000c0de7";
    private static final String CSADMIN = "qa.sna.csadmin";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final Random RANDOM = new Random();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 3, 10, 20);

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaSnaClock() {
            return new MutableClock(NOW);
        }
    }

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private CapturePriorityProperties priority;
    @MockitoSpyBean
    private SefazDistService nfe;
    @MockitoSpyBean
    private SefazCteDistService cte;
    @MockitoSpyBean
    private NfseAdnService adn;
    @MockitoSpyBean
    private FirmIntegrationService integrations;
    @Autowired
    private MutableClock clock;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<String> firms = new CopyOnWriteArrayList<>();
    private final String prefix = "qasna" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final List<String> cnpjs = new ArrayList<>();
    private final CountDownLatch gate = new CountDownLatch(1);
    private final AtomicInteger nfeCalls = new AtomicInteger();
    private final AtomicInteger cteCalls = new AtomicInteger();
    private final AtomicInteger adnCalls = new AtomicInteger();

    private String firmA;
    private String firmB;
    private String full;     // A: all plans + certificate
    private String waiting;  // A: all plans + certificate (NF-e waiting in the test)
    private String bare;     // A: plan without any capture service
    private String other;    // B
    private String noCert;   // A: all plans, no certificate

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }
    }

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null && (connection.startsWith("jdbc:mysql://localhost:")
                || connection.startsWith("jdbc:mysql://127.0.0.1:")), "only against a local MySQL - connected to " + connection);
        clock.set(NOW);
        priority.setEnabled(true);
        priority.setAllSourcesEnabled(true);
        removeFirm(PLATFORM_FIRM);
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
        doReturn("chave-ficticia").when(integrations).getApiKey(any(UUID.class), any());
        doAnswer(i -> {
            nfeCalls.incrementAndGet();
            gate.await(20, TimeUnit.SECONDS);
            return null;
        }).when(nfe).capture(any(Company.class), anyString());
        doAnswer(i -> {
            cteCalls.incrementAndGet();
            gate.await(20, TimeUnit.SECONDS);
            return null;
        }).when(cte).capture(any(Company.class), anyInt(), anyString());
        doAnswer(i -> {
            adnCalls.incrementAndGet();
            gate.await(20, TimeUnit.SECONDS);
            return null;
        }).when(adn).capture(any(Company.class), anyString());

        rawFirm(PLATFORM_FIRM, "CS Hub (teste QA)", null);
        user(PLATFORM_FIRM, CSADMIN, "ADMIN", null);
        firmA = firm("Escritorio Alfa", "ACTIVE");
        firmB = firm("Escritorio Beta", "ACTIVE");
        String all = plan(firmA, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        String none = plan(firmA, PlanServiceEnum.FISCAL_XML_IMPORT);
        String planB = plan(firmB, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        full = company(firmA, "Textil Exemplo Ltda", "PE", all);
        waiting = company(firmA, "Confeccao Modelo ME", "PE", all);
        bare = company(firmA, "Comercio Teste Ltda", "PE", none);
        noCert = company(firmA, "Servicos Ficticios Ltda", "PE", all);
        other = company(firmB, "Industria Ficticia SA", "PE", planB);
        certificate(full);
        certificate(waiting);
        certificate(other);
        user(firmA, "carla.admin", "ADMIN", null);
        user(firmA, "ana.fiscal", "EMPLOYEE", "FISCAL");
        user(firmB, "admin.beta", "ADMIN", null);
    }

    @AfterEach
    void tearDown() {
        gate.countDown();
        try {
            // sensitive data never reaches the logs (CNPJ, login, e-mail)
            for (ILoggingEvent event : logs.list) {
                String text = event.getFormattedMessage();
                for (String cnpj : cnpjs) {
                    assertThat(text).as("CNPJ no log").doesNotContain(cnpj);
                }
                assertThat(text).as("login/e-mail no log").doesNotContain(prefix).doesNotContain("@exemplo.test");
            }
        } finally {
            rootLogger.detachAppender(logs);
            priority.setAllSourcesEnabled(false);
            for (String f : firms) {
                removeFirm(f);
            }
            firms.clear();
            removeFirm(PLATFORM_FIRM);
        }
    }

    @Test
    void routesNeedATokenAndTheAdminProfile() throws Exception {
        assertThat(post("/capture-panel/companies/" + full + "/sync-now", null).status()).isEqualTo(401);
        assertThat(post("/platform/capture-panel/companies/" + full + "/sync-now", null).status()).isEqualTo(401);
        assertThat(post("/capture-panel/companies/" + full + "/sync-now", token("ana.fiscal")).status()).isEqualTo(403);
        assertThat(post("/platform/capture-panel/companies/" + full + "/sync-now", token("carla.admin")).status())
                .isIn(401, 403);
        assertThat(count("sefaz_dist_control", full)).isZero();
    }

    /** CA-SNA-09: chave desligada = comportamento de hoje, sem sources, sem tocar nas outras fontes. */
    @Test
    void switchOffKeepsTheOldBodyAndNeverCallsTheOtherSources() throws Exception {
        priority.setAllSourcesEnabled(false);
        Resp r = post("/capture-panel/companies/" + full + "/sync-now", token("carla.admin"));
        assertThat(r.status()).as(r.raw()).isIn(200, 202);
        assertThat(r.body().has("sources")).isFalse();
        assertThat(r.body().has("requestId")).isTrue();
        Thread.sleep(500);
        assertThat(nfeCalls.get() + cteCalls.get() + adnCalls.get()).isZero();
        JsonNode panel = get("/capture-panel", token("carla.admin")).body();
        assertThat(panel.get("syncNowAllSources").asBoolean()).isFalse();
    }

    /** CA-SNA-01, 03 e lease liberada: chave ligada, fontes na ordem, 2o clique ALREADY_RUNNING, lease volta a NULL. */
    @Test
    void allSourcesStartedThenAlreadyRunningThenLeaseReleased() throws Exception {
        String carla = token("carla.admin");
        assertThat(get("/capture-panel", carla).body().get("syncNowAllSources").asBoolean()).isTrue();
        Resp r = post("/capture-panel/companies/" + full + "/sync-now", carla);
        assertThat(r.status()).as(r.raw()).isEqualTo(202);
        JsonNode sources = r.body().get("sources");
        assertThat(names(sources)).containsExactly("SIEG", "SEFAZ_NFE", "SEFAZ_CTE", "ADN");
        assertThat(statuses(sources)).containsExactly("STARTED", "STARTED", "STARTED", "STARTED");
        assertThat(r.raw()).doesNotContain("cnpj").doesNotContain("Textil");
        // the background run holds the NF-e lease (the gate keeps the fake capture open)
        waitFor(() -> nfeCalls.get() == 1);
        assertThat(leaseOwner("sefaz_dist_control", full)).isNotNull();
        assertThat(leaseUntilFuture("sefaz_dist_control", full)).isTrue();
        // second click: the NF-e is already running and is not called again
        Resp second = post("/capture-panel/companies/" + full + "/sync-now", carla);
        assertThat(second.status()).as(second.raw()).isEqualTo(202);
        assertThat(statuses(second.body().get("sources")).get(1)).isEqualTo("ALREADY_RUNNING");
        assertThat(nfeCalls.get()).isEqualTo(1);
        gate.countDown();
        waitFor(() -> leaseOwner("sefaz_dist_control", full) == null && leaseOwner("nfse_adn_control", full) == null);
        assertThat(nfeCalls.get()).isEqualTo(1);
        assertThat(adnCalls.get()).isEqualTo(1);
        assertThat(cteCalls.get()).isEqualTo(1);
    }

    /** CA-SNA-02: espera obrigatoria respeitada - nenhuma chamada e next_query_at intacto. */
    @Test
    void waitingIsRespectedAndNextQueryAtIsUntouched() throws Exception {
        LocalDateTime next = LocalDateTime.now().plusMinutes(52); // JVM zone, as the NF-e control stores it
        jdbc.update("INSERT INTO sefaz_dist_control (id, company_id, ult_nsu, next_query_at, deleted, created_by, created_date)"
                + " VALUES (?, ?, 1, ?, 0, 'qa', ?)", UUID.randomUUID().toString(), waiting, Timestamp.valueOf(next),
                Timestamp.valueOf(NOW));
        // the service clock is the fixed Recife one: put the wait after it, whatever the JVM zone
        jdbc.update("UPDATE sefaz_dist_control SET next_query_at = ? WHERE company_id = ?",
                Timestamp.from(clock.instant().plusSeconds(52 * 60)), waiting);
        Timestamp stored = jdbc.queryForObject("SELECT next_query_at FROM sefaz_dist_control WHERE company_id = ?",
                Timestamp.class, waiting);
        Resp r = post("/capture-panel/companies/" + waiting + "/sync-now", token("carla.admin"));
        assertThat(r.status()).as(r.raw()).isEqualTo(202);
        JsonNode nfeLine = r.body().get("sources").get(1);
        assertThat(nfeLine.get("status").asText()).isEqualTo("WAITING");
        assertThat(nfeLine.get("retryAt").asText()).endsWith("-03:00");
        gate.countDown();
        waitFor(() -> adnCalls.get() == 1);
        assertThat(nfeCalls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT next_query_at FROM sefaz_dist_control WHERE company_id = ?", Timestamp.class, waiting))
                .isEqualTo(stored);
        assertThat(leaseOwner("sefaz_dist_control", waiting)).isNull();
    }

    /** CA-SNA-04 e 06: sem certificado = NOT_APPLICABLE com motivo; sem nenhuma fonte = 409 com sources. */
    @Test
    void notApplicableReasonsAndNothingApplicable() throws Exception {
        String carla = token("carla.admin");
        Resp r = post("/capture-panel/companies/" + noCert + "/sync-now", carla);
        assertThat(r.status()).as(r.raw()).isEqualTo(202);
        for (int i = 1; i <= 3; i++) {
            assertThat(r.body().get("sources").get(i).get("status").asText()).isEqualTo("NOT_APPLICABLE");
            assertThat(r.body().get("sources").get(i).get("notApplicableReason").asText()).isEqualTo("NO_CERTIFICATE");
        }
        Resp nothing = post("/capture-panel/companies/" + bare + "/sync-now", carla);
        assertThat(nothing.status()).as(nothing.raw()).isEqualTo(409);
        assertThat(nothing.body().get("code").asText()).isEqualTo("error.capture.syncnow.nothing.applicable");
        assertThat(statuses(nothing.body().get("sources"))).containsOnly("NOT_APPLICABLE");
        assertThat(count("sefaz_dist_control", bare) + count("nfse_adn_control", bare)).isZero();
    }

    /** CA-SNA-07 e 08: outro escritorio 404 e nada reservado; escritorio bloqueado. */
    @Test
    void isolationAndBlockedFirm() throws Exception {
        Resp r = post("/capture-panel/companies/" + other + "/sync-now", token("carla.admin"));
        assertThat(r.status()).isEqualTo(404);
        assertThat(count("sefaz_dist_control", other) + count("nfse_adn_control", other)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM capture_priority_requests WHERE company_id = ?", Integer.class, other)).isZero();
        assertThat(r.raw()).doesNotContain("Industria");
        jdbc.update("UPDATE firm_subscriptions SET status = 'BLOCKED' WHERE accounting_firm_id = ?", firmB);
        Resp blocked = post("/capture-panel/companies/" + other + "/sync-now", token("admin.beta"));
        assertThat(blocked.status()).as(blocked.raw()).isEqualTo(403);
        assertThat(blocked.body().get("code").asText()).isEqualTo("error.firm.access.blocked");
        Resp platform = post("/platform/capture-panel/companies/" + other + "/sync-now", token(CSADMIN));
        assertThat(platform.status()).as(platform.raw()).isEqualTo(409);
        assertThat(platform.body().get("code").asText()).isEqualTo("error.capture.priority.firm.blocked");
        assertThat(count("sefaz_dist_control", other) + count("nfse_adn_control", other)).isZero();
        assertThat(nfeCalls.get() + cteCalls.get() + adnCalls.get()).isZero();
    }

    /** Cliques simultaneos geram uma unica execucao por fonte. */
    @Test
    void parallelClicksStartEachSourceOnlyOnce() throws Exception {
        String carla = token("carla.admin");
        List<CompletableFuture<Resp>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return post("/capture-panel/companies/" + full + "/sync-now", carla);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
        }
        int startedNfe = 0;
        for (CompletableFuture<Resp> call : calls) {
            Resp r = call.get(30, TimeUnit.SECONDS);
            assertThat(r.status()).as(r.raw()).isEqualTo(202);
            if ("STARTED".equals(r.body().get("sources").get(1).get("status").asText())) {
                startedNfe++;
            }
        }
        assertThat(startedNfe).isEqualTo(1);
        gate.countDown();
        waitFor(() -> leaseOwner("sefaz_dist_control", full) == null && leaseOwner("nfse_adn_control", full) == null);
        assertThat(nfeCalls.get()).isEqualTo(1);
        assertThat(adnCalls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sefaz_dist_control WHERE company_id = ?", Integer.class, full)).isEqualTo(1);
    }

    // ---- helpers

    private static List<String> names(JsonNode sources) {
        List<String> out = new ArrayList<>();
        sources.forEach(s -> out.add(s.get("source").asText()));
        return out;
    }

    private static List<String> statuses(JsonNode sources) {
        List<String> out = new ArrayList<>();
        sources.forEach(s -> out.add(s.get("status").asText()));
        return out;
    }

    private void waitFor(java.util.function.BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 15_000;
        while (!condition.getAsBoolean()) {
            assertThat(System.currentTimeMillis()).as("timeout waiting").isLessThan(end);
            Thread.sleep(100);
        }
    }

    private int count(String table, String company) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE company_id = ?", Integer.class, company);
    }

    private String leaseOwner(String table, String company) {
        List<String> rows = jdbc.queryForList("SELECT lease_owner FROM " + table + " WHERE company_id = ?", String.class, company);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean leaseUntilFuture(String table, String company) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE company_id = ? AND lease_until > ? AND lease_until <= ?",
                Integer.class, company, utc(0), utc(16 * 60));
        return n != null && n == 1;
    }

    /** The fixed clock as the UTC wall time the lease columns use. */
    private LocalDateTime utc(int plusSeconds) {
        return clock.instant().plusSeconds(plusSeconds).atZone(java.time.ZoneOffset.UTC).toLocalDateTime();
    }

    private Resp post(String path, String token) throws Exception {
        return call("POST", path, token);
    }

    private Resp get(String path, String token) throws Exception {
        return call("GET", path, token);
    }

    private Resp call(String method, String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        b.method(method, HttpRequest.BodyPublishers.noBody());
        HttpResponse<String> response = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(response.statusCode(), response.body(), json);
    }

    private String token(String login) throws Exception {
        String fullLogin = CSADMIN.equals(login) ? login : prefix + login;
        String auth = Base64.getEncoder().encodeToString((fullLogin + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/auth"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    private String firm(String name, String status) {
        String id = UUID.randomUUID().toString();
        rawFirm(id, name + " " + prefix, status);
        firms.add(id);
        return id;
    }

    private void rawFirm(String id, String name, String status) {
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now, name);
        if (status != null) {
            jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                    + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, status, now);
        }
    }

    private String plan(String firm, PlanServiceEnum... services) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano Teste', ?)",
                id, Timestamp.valueOf(NOW), firm);
        for (PlanServiceEnum service : services) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    private String company(String firm, String name, String uf, String plan) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        String cnpj = cnpj(digits(8), "0001");
        cnpjs.add(cnpj);
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')",
                document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, ?)", id, now, firm, document, name, uf);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                        + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                java.sql.Date.valueOf(LocalDate.of(2026, 1, 1)), java.sql.Date.valueOf(LocalDate.of(2027, 12, 31)), id, plan);
        return id;
    }

    private void certificate(String company) {
        jdbc.update("INSERT INTO company_certificates (id, company_id, file_path, password_encrypted, valid_until, deleted, created_by,"
                        + " created_date) VALUES (?, ?, 'certificados/ficticio.pfx', 'senha-cifrada-ficticia', ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), company, Timestamp.valueOf(NOW.plusYears(1)), Timestamp.valueOf(NOW));
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')",
                document, now, digits(11));
        String fullLogin = CSADMIN.equals(login) ? login : prefix + login;
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, fullLogin, "Pessoa " + login + " Ficticia",
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void removeFirm(String firm) {
        for (String company : jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm)) {
            for (String table : List.of("capture_priority_requests", "capture_stage_status", "fiscal_xml_sync_control",
                    "sefaz_dist_control", "sefaz_cte_dist_control", "nfse_adn_control", "company_certificates",
                    "capture_period_counts", "recovery_tasks", "subscriptions", "users_companies")) {
                jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", company);
            }
        }
        jdbc.update("DELETE FROM capture_priority_requests WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM recovery_tasks WHERE accounting_firm_id = ?", firm);
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
        }
        jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firm);
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> user : users) {
            for (String table : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings",
                    "password_reset_tokens", "user_access_profiles", "users_companies")) {
                jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", user.get("id"));
            }
        }
        List<String> docs = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        docs.forEach(d -> jdbc.update("DELETE FROM documents WHERE id = ?", d));
        users.forEach(u -> jdbc.update("DELETE FROM documents WHERE id = ?", u.get("document_id")));
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    static String cnpj(String root, String establishment) {
        String base = root + establishment;
        int d1 = check(base, new int[]{5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        int d2 = check(base + d1, new int[]{6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        return base + d1 + d2;
    }

    private static int check(String digits, int[] weights) {
        int sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += (digits.charAt(i) - '0') * weights[i];
        }
        int rest = sum % 11;
        return rest < 2 ? 0 : 11 - rest;
    }

    private static String digits(int length) {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < length; i++) {
            value.append(RANDOM.nextInt(10));
        }
        return value.toString();
    }
}
