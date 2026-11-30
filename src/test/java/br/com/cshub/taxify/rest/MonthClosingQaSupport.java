package br.com.cshub.taxify.rest;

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
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** HTTP and fixtures shared by the QA tests of the month closing that go through the real server (fictitious data). */
class MonthClosingQaSupport {

    static final String PASSWORD = "SenhaDeTeste2026";
    static final Random RANDOM = new Random();
    final HttpClient http = HttpClient.newHttpClient();
    final JdbcTemplate jdbc;
    final ObjectMapper json;
    final PasswordEncoder encoder;
    final int port;
    final LocalDateTime now;
    final String prefix = "qafm" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";

    MonthClosingQaSupport(JdbcTemplate jdbc, ObjectMapper json, PasswordEncoder encoder, int port, LocalDateTime now) {
        this.jdbc = jdbc;
        this.json = json;
        this.encoder = encoder;
        this.port = port;
        this.now = now;
    }

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }

        String code() {
            JsonNode b = body();
            return b.has("code") ? b.get("code").asText() : null;
        }
    }

    Resp call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        b.header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(r.statusCode(), r.body(), json);
    }

    String token(String login, boolean raw) throws Exception {
        String full = raw ? login : prefix + login;
        String auth = Base64.getEncoder().encodeToString((full + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        Resp r = call("POST", "/auth", null, "{\"auth\":\"" + auth + "\"}");
        if (r.status() != 200) {
            throw new AssertionError("login " + login + ": " + r.raw());
        }
        return r.body().get("token").asText();
    }

    String rawFirm(String id, String name, String status) {
        Timestamp at = Timestamp.valueOf(now);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, at, name);
        if (status != null) {
            jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                    + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, status, at);
        }
        return id;
    }

    String company(String firm, String name, String cnpj, String regime) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp at = Timestamp.valueOf(now);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", document, at, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf, tax_regime_type,"
                + " opening_date) VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE', ?, '2019-05-01')", id, at, firm, document, name, regime);
        return id;
    }

    String user(String firm, String login, String profile, String accessProfile, boolean raw) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp at = Timestamp.valueOf(now);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')", document, at, digits(11));
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login, name, email, password)"
                        + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)", id, at, profile, firm, document, raw ? login : prefix + login,
                "Pessoa " + login + " Ficticia", login + "." + prefix + "@exemplo.test", encoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    void removeFirm(String firm) {
        List<String> companies = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        for (String c : companies) {
            jdbc.update("DELETE n FROM efisco_extract_notes n JOIN efisco_extracts e ON e.id = n.extract_id WHERE e.company_id = ?", c);
            for (String table : List.of("company_obligations", "company_obligation_settings", "efisco_extracts", "company_tax_regimes", "users_companies",
                    "assessment_month_cfop_totals", "assessment_month_totals", "assessment_summary_changes", "assessment_summary_companies", "pendencies",
                    "subscriptions")) {
                jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", c);
            }
        }
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> u : users) {
            for (String table : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings", "password_reset_tokens",
                    "user_access_profiles", "users_companies")) {
                jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", u.get("id"));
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

    String def(String code, String rule, Integer day, String nonBusiness, String regimesJson, String mode, String validFrom) {
        return "{\"code\":\"" + code + "\",\"name\":\"QA " + code + "\",\"kind\":\"DECLARATION\",\"periodicity\":\"MONTHLY\",\"dueRule\":\"" + rule
                + "\",\"dueMonthOffset\":1,\"nonBusinessDayRule\":\"" + nonBusiness + "\",\"defaultMode\":\"" + mode + "\",\"regimes\":" + regimesJson
                + ",\"sourceReference\":\"Fonte ficticia de QA\",\"validFrom\":\"" + validFrom + "\"" + (day == null ? "" : ",\"dueDay\":" + day) + "}";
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

    static String digits(int length) {
        StringBuilder v = new StringBuilder();
        for (int i = 0; i < length; i++) {
            v.append(RANDOM.nextInt(10));
        }
        return v.toString();
    }
}
