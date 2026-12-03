package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TestPfxFactory;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Base of the QA by real HTTP (random port, java.net.http) of the temporary flag
 * taxify.certificate.import.allow-without-encryption-key (decision of 02/12). Each subclass fixes the key and the flag;
 * this class creates a fictitious firm/admin/company, drives preview, start and items, reads the stored row and checks
 * that no log event carries the password, CNPJ, company name or base64. Only against a local MySQL.
 */
abstract class CertificateImportKeyModesQaSupport {

    static final String PASSWORD = "SenhaDeTeste2026";
    static final String PFX_PASSWORD = "S3nh4-Sigilosa-QA";
    static final String CNPJ = "11222333000181";
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0);
    private static final java.util.Random RANDOM = new java.util.Random();

    @LocalServerPort
    int port;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PasswordEncoder passwordEncoder;

    final HttpClient http = HttpClient.newHttpClient();
    final String prefix = "qakm" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    String firm;
    String company;
    String admin;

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
    void setUpBase() throws Exception {
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        System.out.println("QA-JDBC-URL " + url);
        logs.start();
        rootLogger.addAppender(logs);
        firm = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", firm, now, "Escritorio KM " + prefix);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), firm, now);
        String doc = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", doc, now, CNPJ);
        company = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE')", company, now, firm, doc, "Empresa Ficticia KM Ltda");
        String userDoc = UUID.randomUUID().toString();
        StringBuilder cpf = new StringBuilder();
        for (int i = 0; i < 11; i++) {
            cpf.append(RANDOM.nextInt(10));
        }
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')", userDoc, now, cpf.toString());
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login, name, email, password)"
                        + " VALUES (?, 0, ?, 'qa', 'ADMIN', ?, ?, ?, 'Pessoa Admin Ficticia', ?, ?)", UUID.randomUUID().toString(), now, firm, userDoc,
                prefix + "admin", "admin." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        String auth = Base64.getEncoder().encodeToString((prefix + "admin:" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        Resp login = send("POST", "/auth", "{\"auth\":\"" + auth + "\"}", null);
        assertThat(login.status()).as(login.raw()).isEqualTo(200);
        admin = login.body().get("token").asText();
    }

    @AfterEach
    void tearDownBase() {
        rootLogger.detachAppender(logs);
        jdbc.update("DELETE cc FROM company_certificates cc JOIN companies c ON c.id = cc.company_id WHERE c.accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM certificate_import_batches WHERE accounting_firm_id = ?", firm);
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> u : users) {
            for (String t : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings", "password_reset_tokens",
                    "user_access_profiles", "users_companies")) {
                jdbc.update("DELETE FROM " + t + " WHERE user_id = ?", u.get("id"));
            }
        }
        String docId = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, company);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM documents WHERE id = ?", docId);
        for (Map<String, Object> u : users) {
            jdbc.update("DELETE FROM documents WHERE id = ?", u.get("document_id"));
        }
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    Map<String, Object> item(int ref) {
        Instant until = Instant.now().plus(300, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        byte[] pfx = TestPfxFactory.eCnpj("RAZAO SIGILOSA QA", CNPJ, Instant.now().minus(30, ChronoUnit.DAYS), until, PFX_PASSWORD);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ref", ref);
        m.put("contentBase64", Base64.getEncoder().encodeToString(pfx));
        m.put("password", PFX_PASSWORD);
        return m;
    }

    Resp post(String path, Object body) throws Exception {
        return send("POST", path, body == null ? null : json.writeValueAsString(body), admin);
    }

    Resp send(String method, String path, String body, String token) throws Exception {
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

    JsonNode settings() throws Exception {
        Resp r = send("GET", "/certificate-imports/settings", null, admin);
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    int storedCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM company_certificates WHERE company_id = ?", Integer.class, company);
    }

    /** Preview + start + items; returns the status of each step. */
    List<Integer> flow() throws Exception {
        List<Integer> statuses = new ArrayList<>();
        Resp preview = post("/certificate-imports/preview", Map.of("items", List.of(item(1))));
        statuses.add(preview.status());
        Resp start = post("/certificate-imports", Map.of("expectedFiles", 1));
        statuses.add(start.status());
        if (start.status() == 201) {
            String batch = start.body().get("batchId").asText();
            Resp items = post("/certificate-imports/" + batch + "/items", Map.of("items", List.of(item(1))));
            statuses.add(items.status());
            assertThat(items.raw()).doesNotContain(PFX_PASSWORD);
            post("/certificate-imports/" + batch + "/finish", null);
        } else {
            assertThat(start.code()).isEqualTo("error.certificate.import.encryption.key.missing");
            assertThat(preview.code()).isEqualTo("error.certificate.import.encryption.key.missing");
        }
        assertThat(preview.raw()).doesNotContain(PFX_PASSWORD);
        return statuses;
    }

    void assertLogsClean(boolean expectUnencryptedWarn) {
        List<String> forbidden = List.of(PFX_PASSWORD, CNPJ, "11.222.333", "RAZAO SIGILOSA", "Empresa Ficticia KM", PASSWORD);
        int warn = 0;
        for (ILoggingEvent e : logs.list) {
            String text = e.getFormattedMessage() + " " + (e.getThrowableProxy() == null ? ""
                    : ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(e.getThrowableProxy()));
            for (String f : forbidden) {
                assertThat(text).as("log " + e.getLoggerName() + ": " + text).doesNotContain(f);
            }
            if (text.contains("certificate.import.batch.without.encryption")) {
                warn++;
            }
        }
        System.out.println("QA-LOGS eventos=" + logs.list.size() + " warnSemCriptografia=" + warn);
        assertThat(warn > 0).as("WARN certificate.import.batch.without.encryption").isEqualTo(expectUnencryptedWarn);
    }
}
