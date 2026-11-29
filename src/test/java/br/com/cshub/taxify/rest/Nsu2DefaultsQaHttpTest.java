package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.IntegrationKeyProperties;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.service.capture.nsu.NsuCaptureService;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.service.integration.FirmIntegrationKeyBackfill;
import br.com.cshub.taxify.integration.mail.MailMessage;
import br.com.cshub.taxify.integration.mail.MailSender;
import br.com.cshub.taxify.support.IntegrationTest;
import br.com.cshub.taxify.support.NsuXmls;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.E3;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA, NSU fase 2 ondas 2 e 3 (Q-N2-03/04): credential (cipher on, validation on, fingerprint, 409, key change, rollback) and
 * read failures / platform routes by real HTTP, against a fake SIEG that is a real HTTP server (the real Feign provider
 * talks to it: 401 = INVALID, slow = UNVERIFIED). Fictitious data; logs, tables and e-mails are scanned for secrets.
 */
@IntegrationTest
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "taxify.saas.purge-enabled=false", "taxify.saas.trial-notice-enabled=false", "taxify.saas.access-enabled=false",
        "taxify.pendency-alerts.enabled=false", "taxify.password.reset-purge-enabled=false",
        "taxify.capture-priority.purge-enabled=false", "fiscal-xml.sync.storage-path=target/nsu23-qa-xml",
        "fiscal-xml.sync.enabled=false", "fiscal-xml.rectification.enabled=false", "fiscal-xml.purge.enabled=false",
        "sefaz.dist.enabled=false", "taxify.sefaz-cte.enabled=false", "nfse.adn.enabled=false", "audit.enabled=false", "pendencies.enabled=false",
        "acessorias.sync-enabled=false", "billing.sync-enabled=false", "efisco.sync.enabled=false",
        "efisco.certidao.enabled=false", "taxify.cte.link-enabled=false", "taxify.cte.reparse-enabled=false",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "taxify.sieg-nsu.parallel-check.enabled=false",
        "taxify.sieg-nsu.range-per-minute=1000", "taxify.sieg-nsu.rate-limited-retries=0",
        "taxify.sieg-nsu.alerts-platform-emails=plataforma@exemplo.test",
        "taxify.platform.admin-logins=qa.n23.csadmin", "taxify.platform.firm-id=" + Nsu2DefaultsQaHttpTest.PLATFORM_FIRM,
        "spring.datasource.hikari.maximum-pool-size=8"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class Nsu2DefaultsQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-4000-8000-0000000023ff";
    static final String KEY1 = "chave-ficticia-0001-abcdef";
    static final String KEY2 = "chave-ficticia-0002-123456";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final Random RANDOM = new Random();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 27, 10, 0);
    private static final String ISSUED = "2026-11-10T10:00:00-03:00";

    /** The SIEG of the QA: a real HTTP server on a random local port. Never the real SIEG. */
    static final HttpServer SIEG;
    static final Map<Long, byte[]> DOCS = new ConcurrentHashMap<>();
    static final List<String> KEYS_SEEN = new CopyOnWriteArrayList<>();
    static volatile long first = 563888;
    static volatile long last = 1214885;

    static {
        try {
            SIEG = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        SIEG.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String key = exchange.getRequestHeaders().getFirst("X-API-Key");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] out;
            int status = 200;
            String type = "application/json";
            if (path.endsWith("/create-jwt")) {
                out = "\"jwt-ficticio\"".getBytes(StandardCharsets.UTF_8);
            } else if (key != null && key.contains("recusada")) {
                status = 401;
                out = "{\"IsSuccess\":false,\"ErrorMessage\":\"texto cru do provedor\"}".getBytes(StandardCharsets.UTF_8);
            } else {
                KEYS_SEEN.add(key);
                if (key != null && key.contains("lenta")) {
                    try {
                        Thread.sleep(4000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (path.endsWith("/consultar-nsu")) {
                    out = ("{\"IsSuccess\":true,\"IsFailure\":false,\"StatusCode\":200,\"Data\":{\"PrimeiroNsu\":" + first
                            + ",\"UltimoNsu\":" + last + "}}").getBytes(StandardCharsets.UTF_8);
                } else {
                    type = "application/zip";
                    List<byte[]> xmls = new ArrayList<>();
                    Matcher m = Pattern.compile("\\d+").matcher(body);
                    while (m.find()) {
                        byte[] doc = DOCS.get(Long.parseLong(m.group()));
                        if (doc != null) {
                            xmls.add(doc);
                        }
                    }
                    out = NsuXmls.zip(xmls);
                }
            }
            exchange.getResponseHeaders().add("Content-Type", type);
            try {
                exchange.sendResponseHeaders(status, out.length);
                exchange.getResponseBody().write(out);
            } catch (IOException ignored) {
                // the client gave up (timeout test)
            } finally {
                exchange.close();
            }
        });
        SIEG.start();
    }

    @DynamicPropertySource
    static void sieg(DynamicPropertyRegistry registry) {
        registry.add("sieg.base-url", () -> "http://127.0.0.1:" + SIEG.getAddress().getPort());
        registry.add("sieg.client-id", () -> "client-ficticio");
        registry.add("sieg.client-secret", () -> "segredo-ficticio");
    }

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock n23Clock() {
            return new MutableClock(NOW);
        }

        @Bean
        @Primary
        Mails n23Mails() {
            return new Mails();
        }
    }

    static class Mails implements MailSender {
        final List<MailMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public void send(MailMessage message) {
            sent.add(message);
        }

        @Override
        public String from() {
            return "taxify@exemplo.test";
        }
    }

    @LocalServerPort
    int port;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MutableClock clock;
    @Autowired
    PasswordEncoder passwordEncoder;
    @Autowired
    Mails mails;
    @Autowired
    NsuCaptureService capture;
    @Autowired
    NsuModeService modes;
    @Autowired
    CaptureStreamRepository streams;
    @Autowired
    FirmIntegrationKeyBackfill backfill;
    @Autowired
    IntegrationKeyProperties keyProperties;

    final HttpClient http = HttpClient.newHttpClient();
    final String prefix = "qan23" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    final List<String> firms = new ArrayList<>();
    String firmA;
    String firmB;
    String companyA;
    ListAppender<ILoggingEvent> logs;

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }
    }

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        System.out.println("QA-JDBC " + url);
        clock.set(NOW);
        mails.sent.clear();
        KEYS_SEEN.clear();
        DOCS.clear();
        first = 563888;
        last = 1214885;
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM accounting_firms WHERE id = ?", Integer.class, PLATFORM_FIRM) == 0) {
            jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'CS Hub Ficticio')",
                    PLATFORM_FIRM, Timestamp.valueOf(NOW));
        }
        firmA = firm("Escritorio N23 Alfa");
        firmB = firm("Escritorio N23 Beta");
        companyA = company(firmA, "Varejo Ficticio Um", E1, plan(firmA));
        company(firmB, "Outro Escritorio Ltda", E3, plan(firmB));
        user(firmA, "carla.admin", "ADMIN", null);
        user(firmA, "ana.fiscal", "EMPLOYEE", "FISCAL");
        user(firmB, "bia.admin", "ADMIN", null);
        String csId = UUID.randomUUID().toString();
        removePlatformAdmin();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES ('00000000-0000-4000-8000-0000000023fe', 0, ?, 'qa', '52998224725', 'CPF')",
                Timestamp.valueOf(NOW));
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'qa', 'ADMIN', ?, '00000000-0000-4000-8000-0000000023fe', 'qa.n23.csadmin', 'Admin Plataforma Ficticio',"
                        + " 'plataforma.admin@exemplo.test', ?)", csId, Timestamp.valueOf(NOW), PLATFORM_FIRM, passwordEncoder.encode(PASSWORD));
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
        keyProperties.setDecryptOnStartup(false);
        List<String> leaked = new ArrayList<>();
        for (ILoggingEvent event : logs.list) {
            String message = event.getFormattedMessage();
            for (String secret : List.of(KEY1, KEY2, "chave-ficticia", E1, E3, OUTSIDER, "Varejo Ficticio", "texto cru do provedor",
                    "enc:v1:", "jwt-ficticio", "segredo-ficticio")) {
                if (message.contains(secret)) {
                    leaked.add(secret + " -> " + message);
                }
            }
        }
        removePlatformAdmin();
        for (String f : firms) {
            removeFirm(f);
        }
        firms.clear();
        assertThat(leaked).as("sensitive data in the logs").isEmpty();
    }

    @Test
    void withTheDefaultSwitchesTheKeyStaysInTextNothingAsksTheSiegAndTheNsuCycleWorksAsBefore() throws Exception {
        String carla = token("carla.admin");
        String cs = token("qa.n23.csadmin");
        // no key: the NSU cannot be turned on (CT-N2-20, F3)
        Resp none = call("PUT", "/platform/firms/" + firmA + "/capture-providers", cs, "{\"mode\":\"NSU\"}");
        System.out.println("QA-DEF-NOKEY " + none.status() + " " + none.raw());
        assertThat(none.status()).isEqualTo(409);

        Resp saved = call("PUT", "/integrations/SIEG/api-key", carla, "{\"apiKey\":\"" + KEY1 + "\"}");
        assertThat(saved.status()).as(saved.raw()).isEqualTo(200);
        System.out.println("QA-DEF-SAVED " + saved.raw());
        assertThat(saved.raw()).doesNotContain(KEY1);
        assertThat(KEYS_SEEN).as("validation is off: the SIEG is not asked on save").isEmpty();
        assertThat(jdbc.queryForObject("SELECT api_key FROM firm_integrations WHERE accounting_firm_id = ?", String.class, firmA))
                .isEqualTo(KEY1);
        // the same key in another firm is still refused (compared in text), with no fingerprint/secret key
        Resp dup = call("PUT", "/integrations/SIEG/api-key", token("bia.admin"), "{\"apiKey\":\"" + KEY1 + "\"}");
        System.out.println("QA-DEF-DUP " + dup.status() + " " + dup.raw());
        assertThat(dup.status()).isEqualTo(409);

        Resp on = call("PUT", "/platform/firms/" + firmA + "/capture-providers", cs, "{\"mode\":\"NSU\"}");
        System.out.println("QA-DEF-ON " + on.status() + " " + on.raw());
        // N2-RN-18(a): without CERT_ENCRYPTION_KEY a NEW firm cannot be turned on; the pilot (already on) keeps running
        assertThat(on.status()).isEqualTo(409);
        assertThat(on.body().get("code").asText()).isEqualTo("error.capture.nsu.encryption.key.missing");
        modes.configure(UUID.fromString(firmA), RetrievalMode.NSU, null, "qa");
        String stream = streams.ensureFirmStream(UUID.fromString(firmA), "SIEG", "NSU", Instant.now()).id();
        jdbc.update("UPDATE capture_stream SET cursor_value = 0 WHERE id = ?", stream);
        first = 1;
        last = 4;
        for (long nsu = 1; nsu <= 4; nsu++) {
            DOCS.put(nsu, NsuXmls.nfe(E1, OUTSIDER, ISSUED, (int) nsu));
        }
        NsuCaptureService.CycleResult done = capture.runCycle(UUID.fromString(firmA), NsuCaptureService.Trigger.SCHEDULED);
        assertThat(done.status()).isEqualTo(NsuCaptureService.Status.DONE);
        assertThat(documents()).isEqualTo(4);
        assertThat(KEYS_SEEN).isNotEmpty().allMatch(KEY1::equals);
        // a second key change keeps working and stays in text
        assertThat(call("PUT", "/integrations/SIEG/api-key", carla, "{\"apiKey\":\"" + KEY2 + "\"}").status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT api_key FROM firm_integrations WHERE accounting_firm_id = ?", String.class, firmA))
                .isEqualTo(KEY2);
        // the way back with no secret key is a no-op (nothing to decrypt, no failure)
        jdbc.update("DELETE FROM routine_runs WHERE routine IN ('firm-integration-decrypt', 'firm-integration-encrypt')");
        backfill.onStartup();
        assertThat(jdbc.queryForObject("SELECT api_key FROM firm_integrations WHERE accounting_firm_id = ?", String.class, firmA))
                .isEqualTo(KEY2);
        assertThat(mails.sent).isEmpty();
    }

    // ------------------------------------------------------------------ helpers (as in NsuQaHttpTest)

    private void removePlatformAdmin() {
        jdbc.update("DELETE FROM users WHERE login = 'qa.n23.csadmin'");
        jdbc.update("DELETE FROM documents WHERE id = '00000000-0000-4000-8000-0000000023fe'");
    }

    private int documents() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, companyA);
    }

    private Resp call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(response.statusCode(), response.body(), json);
    }

    private String token(String login) throws Exception {
        String full = login.startsWith("qa.") ? login : prefix + login;
        String auth = Base64.getEncoder().encodeToString((full + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/auth"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    private String firm(String name) {
        String id = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now,
                name + " " + prefix);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, now);
        firms.add(id);
        return id;
    }

    private String plan(String firm) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano NSU', ?)",
                id, Timestamp.valueOf(NOW), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", id);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'SIEG_INTEGRATION')", id);
        return id;
    }

    private String company(String firm, String name, String cnpj, String plan) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW.minusDays(90));
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')",
                document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE')", id, now, firm, document, name);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'qa', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(), now, id, plan);
        return id;
    }

    private void user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        StringBuilder cpf = new StringBuilder();
        for (int i = 0; i < 11; i++) {
            cpf.append(RANDOM.nextInt(10));
        }
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')",
                document, now, cpf.toString());
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, prefix + login, "Pessoa " + login + " Ficticia",
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
    }

    private void removeFirm(String firm) {
        for (String stream : jdbc.queryForList("SELECT id FROM capture_stream WHERE scope_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM capture_stream_daily_stats WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_read_failures WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_stream_alerts WHERE stream_id = ?", stream);
        }
        jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
        jdbc.update("DELETE FROM provider_rate_slots WHERE scope_key = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        for (String company : jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", company);
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", company);
            for (int pass = 0; pass < 3; pass++) {
                for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE"
                        + " table_schema = DATABASE() AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                    try {
                        jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", company);
                    } catch (DataAccessException ignored) {
                        // a child table first - the next pass
                    }
                }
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
        List<String> documents = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        documents.forEach(document -> jdbc.update("DELETE FROM documents WHERE id = ?", document));
        users.forEach(user -> jdbc.update("DELETE FROM documents WHERE id = ?", user.get("document_id")));
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }
}
