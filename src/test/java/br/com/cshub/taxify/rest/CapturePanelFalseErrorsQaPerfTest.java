package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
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
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA dos falsos erros do painel da captura (spec 2026-11-30) por HTTP real: PF com CPF = nao se aplica, documento ausente ou
 * invalido e UF ausente = cadastro incompleto, falha transitoria do SIEG pela volta real da fila; consistencia entre lista,
 * detalhe, summary.byStatus, filtro situacao= e tipo=; plataforma sem CNPJ; com as chaves de completude ligadas e desligadas.
 * {@code qa.keep=true} nao apaga a massa (para o front). So roda com DB_HOST=localhost. Dados ficticios.
 */
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "QA_PERF300", matches = "1")
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=qafp.csadmin",
        "taxify.platform.firm-id=" + CapturePanelFalseErrorsQaPerfTest.PLATFORM_FIRM,
        "taxify.capture-panel.platform-enabled=true",
        "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-", "fiscal-xml.sync.reference-date=2026-11-30"
})
class CapturePanelFalseErrorsQaPerfTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000c0deb";
    private static final String BASE = "http://localhost:%d/taxify-service/api/v1";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final String PREFIX = "qafp.";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 30, 10, 0);
    private static final boolean KEEP = Boolean.getBoolean("qa.keep");
    private static final String CPF_TEXT = "Este canal exige CNPJ e a empresa não tem (pessoa física): não se aplica";
    private static final String CNPJ_TEXT = "Falta o CNPJ no cadastro da empresa";
    private static final String UF_TEXT = "Falta a UF no cadastro da empresa";

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaFeClock() {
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
    private MutableClock clock;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private CapturePanelProperties panel;
    @Autowired
    private SefazCteProperties cte;

    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<String, String> ids = new TreeMap<>();
    private String firmA;
    private String firmB;
    private String plan;

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        System.out.println("QA-JDBC " + connection);
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        clock.set(NOW);
        firmA = fixed("firm-a");
        firmB = fixed("firm-b");
        for (String f : List.of(firmA, firmB, PLATFORM_FIRM)) {
            removeFirm(f);
        }
    }

    @AfterEach
    void tearDown() {
        cte.setEnabled(false);
        if (!KEEP) {
            for (String f : List.of(firmA, firmB, PLATFORM_FIRM)) {
                removeFirm(f);
            }
        }
    }

    @Test
    void listPerformance() throws Exception {
        firm(firmA, "Escritorio Perf QA", "ACTIVE");
        firm(PLATFORM_FIRM, "CS Hub QA", null);
        plan = plan(firmA);
        user(PLATFORM_FIRM, "csadmin", "ADMIN", null);
        user(firmA, "admin.a", "ADMIN", null);
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            String k = "p" + i;
            int kind = i % 6;
            String number = kind == 0 ? String.format("%011d", 52998224725L) : kind == 1 ? "" : cnpj(String.format("%08d", 40000000 + i), "0001");
            String uf = kind == 2 ? null : "PE";
            all.add(co(k, firmA, "Empresa Perf " + i + " Ltda", number, uf, plan));
        }
        siegControl(all, 30);
        for (int i = 0; i < 300; i++) {
            if (i % 6 == 3) {
                transientFailure("p" + i, "SIEG_RATE_LIMITED", "429", 1 + i % 3, 2 + i % 50);
            }
        }
        String admin = token("admin.a");
        String csadmin = token("csadmin");
        for (String path : List.of("/capture-panel?size=50", "/capture-panel?size=100&situacao=INCOMPLETE_REGISTRATION", "/platform/capture-panel?size=50")) {
            String t = path.startsWith("/platform") ? csadmin : admin;
            for (int i = 0; i < 5; i++) {
                ok(path, t);
            }
            long[] ms = new long[40];
            for (int i = 0; i < ms.length; i++) {
                long s = System.nanoTime();
                ok(path, t);
                ms[i] = (System.nanoTime() - s) / 1_000_000;
            }
            java.util.Arrays.sort(ms);
            System.out.println("QA-PERF300 " + path + " p50=" + ms[ms.length / 2] + "ms p95=" + ms[(int) (ms.length * 0.95) - 1] + "ms max=" + ms[ms.length - 1]);
        }
        removeFirm(firmA);
        removeFirm(PLATFORM_FIRM);
    }

    private String co(String key, String firm, String name, String number, String uf, String plan) {
        String id = fixed(key);
        ids.put(key, id);
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        String type = number.replaceAll("\\D", "").length() == 11 ? "CPF" : "CNPJ";
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, ?)", document, now, number, type);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, ?)", id, now, firm, document, name, uf);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                Date.valueOf(LocalDate.of(2026, 1, 1)), Date.valueOf(LocalDate.of(2027, 12, 31)), id, plan);
        return id;
    }

    private void siegControl(List<String> companies, int attemptMinutesAgo) {
        Timestamp now = Timestamp.valueOf(NOW);
        Timestamp attempt = Timestamp.valueOf(NOW.minusMinutes(attemptMinutesAgo));
        Timestamp checked = Timestamp.valueOf(NOW.minusHours(1));
        Date today = Date.valueOf(NOW.toLocalDate());
        for (String company : companies) {
            jdbc.update("INSERT INTO fiscal_xml_sync_control (id, company_id, deleted, created_by, created_date, last_attempt_at,"
                    + " received_events_checked_on, issued_events_checked_on, service_invoices_checked_on)"
                    + " VALUES (?, ?, 0, 'qa', ?, ?, ?, ?, ?)", UUID.randomUUID().toString(), company, now, attempt, today, today, today);
            for (String side : List.of("RECEIVED", "ISSUED")) {
                jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                        + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by, created_date,"
                        + " deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-11', '2026-11-01', '2026-11-29', 0, ?, 0, ?, 'qa', ?, 0)",
                        UUID.randomUUID().toString(), company, side, checked, checked, now);
            }
        }
    }

    private void transientFailure(String key, String code, String providerStatus, int failures, int successHoursAgo) {
        Timestamp failedAt = Timestamp.valueOf(NOW.minusMinutes(40));
        jdbc.update("INSERT INTO capture_stage_status (id, company_id, stage, last_outcome, last_outcome_at, last_failure_at,"
                + " last_success_at, failure_code, provider_status, consecutive_failures, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'SIEG_RECEIVED', 'FAILURE', ?, ?, ?, ?, ?, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), ids.get(key), failedAt, failedAt, Timestamp.valueOf(NOW.minusHours(successHoursAgo)),
                code, providerStatus, failures, Timestamp.valueOf(NOW));
    }

    private String fixed(String name) {
        return UUID.nameUUIDFromBytes(("qafe:" + name).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void firm(String id, String name, String status) {
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now, name);
        if (status != null) {
            jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                    + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, status, now);
        }
    }

    private String plan(String firm) {
        String id = fixed("plan-" + firm);
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano Teste', ?)",
                id, Timestamp.valueOf(NOW), firm);
        for (PlanServiceEnum service : List.of(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION)) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = fixed("user-" + login);
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')", document, now,
                String.format("%011d", Math.abs(login.hashCode()) % 100000000000L));
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, PREFIX + login, "Pessoa " + login + " Ficticia", login + "@exemplo.test",
                passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void portfolio(String user, String company) {
        jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by) VALUES (?, ?, 'MEMBER', 0, ?, 'qa')",
                user, company, Timestamp.valueOf(NOW));
    }

    private void removeFirm(String firm) {
        for (String company : jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm)) {
            for (String table : List.of("fiscal_xml_sync_control", "sefaz_dist_control", "nfse_adn_control", "company_certificates",
                    "fiscal_document_sources", "fiscal_documents", "fiscal_document_day_counts", "capture_count_stale",
                    "capture_period_counts", "subscriptions", "users_companies", "capture_stage_status")) {
                jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", company);
            }
        }
        jdbc.update("DELETE FROM capture_read_failures WHERE stream_id IN (SELECT id FROM capture_stream WHERE scope_id = ?)", firm);
        jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        for (String p : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", p);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", p);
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

    // ============================================================================================ HTTP

    record Resp(int status, String raw) {
    }

    private Resp call(String method, String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(String.format(BASE, port) + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> r = http.send(b.method(method, HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(r.statusCode(), r.body());
    }

    private JsonNode ok(String path, String token) throws Exception {
        Resp r = call("GET", path, token);
        assertThat(r.status()).as(path + " -> " + r.raw()).isEqualTo(200);
        return json.readTree(r.raw());
    }

    private String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((PREFIX + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(String.format(BASE, port) + "/auth"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    private List<String> idsOf(JsonNode view) {
        List<String> out = new ArrayList<>();
        view.at("/page/content").forEach(r -> out.add(r.get("companyId").asText()));
        return out;
    }

    private JsonNode row(JsonNode view, String key) {
        String id = ids.get(key);
        for (JsonNode r : view.at("/page/content")) {
            if (r.get("companyId").asText().equals(id)) {
                return r;
            }
        }
        throw new AssertionError(key + " fora da pagina");
    }
}
