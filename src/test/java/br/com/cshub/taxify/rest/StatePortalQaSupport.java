package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Fixtures and the real HTTP client of the QA of the state portal capture (spec 2026-12-04): fictitious firms, companies
 * (valid fictitious CNPJs), users, synthetic nfeProc XMLs (no real data), zip packages and a multipart builder over
 * java.net.http.
 */
final class StatePortalQaSupport {

    static final String PASSWORD = "SenhaDeTeste2026";
    static final Random RANDOM = new Random();

    final JdbcTemplate jdbc;
    final PasswordEncoder encoder;
    final ObjectMapper json;
    final int port;
    final String prefix;
    final HttpClient http = HttpClient.newHttpClient();
    final List<String> firms = new CopyOnWriteArrayList<>();
    final List<String> cnpjs = new CopyOnWriteArrayList<>();

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }

        String code() {
            JsonNode node = body();
            return node != null && node.has("code") ? node.get("code").asText() : null;
        }
    }

    StatePortalQaSupport(JdbcTemplate jdbc, PasswordEncoder encoder, ObjectMapper json, int port, String prefix) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.json = json;
        this.port = port;
        this.prefix = prefix;
    }

    // ------------------------------------------------------------------ XML and zip

    /** A synthetic nfeProc (fictitious values) of {@code issuer}, issued at {@code day} 10:00 Recife. */
    static byte[] note(String model, String issuer, String recipient, LocalDate day, int number) {
        return note(model, issuer, recipient, day + "T10:00:00-03:00", number);
    }

    static byte[] note(String model, String issuer, String recipient, String dhEmi, int number) {
        String key = key(issuer, model, number);
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\"><NFe><infNFe Id=\"NFe" + key + "\" versao=\"4.00\">"
                + "<ide><cUF>26</cUF><natOp>VENDA</natOp><mod>" + model + "</mod><serie>1</serie><nNF>" + number + "</nNF>"
                + "<dhEmi>" + dhEmi + "</dhEmi><tpNF>1</tpNF></ide>"
                + "<emit><CNPJ>" + issuer + "</CNPJ><xNome>EMITENTE FICTICIO</xNome><enderEmit><cMun>2611606</cMun><UF>PE</UF></enderEmit>"
                + "<IE>123</IE><CRT>1</CRT></emit>"
                + (recipient == null ? "" : "<dest><CNPJ>" + recipient + "</CNPJ><xNome>DESTINATARIO FICTICIO</xNome>"
                + "<enderDest><cMun>2611606</cMun><UF>PE</UF></enderDest></dest>")
                + "<det nItem=\"1\"><prod><cProd>1</cProd><xProd>PRODUTO FICTICIO</xProd><NCM>61091000</NCM><CFOP>5102"
                + "</CFOP><uCom>UN</uCom><qCom>1.0000</qCom><vUnCom>100.00</vUnCom><vProd>100.00</vProd></prod>"
                + "<imposto><ICMS><ICMSSN102><orig>0</orig><CSOSN>102</CSOSN></ICMSSN102></ICMS></imposto></det>"
                + "<total><ICMSTot><vProd>100.00</vProd><vNF>100.00</vNF></ICMSTot></total>"
                + "</infNFe></NFe><protNFe><infProt><chNFe>" + key + "</chNFe><dhRecbto>" + dhEmi + "</dhRecbto>"
                + "<cStat>100</cStat></infProt></protNFe></nfeProc>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    /** A 44-digit fictitious key: UF 26, 2611, the issuer, the model, series 001, the number. */
    static String key(String issuer, String model, int number) {
        String base = "262611" + issuer + model + "001" + String.format("%09d", number) + "1" + "1234567";
        return (base + "0000000000").substring(0, 43) + "0";
    }

    static byte[] zip(Map<String, byte[]> entries) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return buffer.toByteArray();
    }

    // ------------------------------------------------------------------ HTTP

    String url(String path) {
        return "http://localhost:" + port + "/taxify-service/api/v1" + path;
    }

    Resp send(String method, String path, String token, String jsonBody, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url(path)));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        headers.forEach(b::header);
        if (jsonBody != null) {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> response = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(response.statusCode(), response.body(), json);
    }

    Resp get(String path, String token) throws Exception {
        return send("GET", path, token, null, Map.of());
    }

    Resp post(String path, String token, String body) throws Exception {
        return send("POST", path, token, body, Map.of());
    }

    CompletableFuture<Resp> postAsync(String path, String token, String body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url(path))).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(r -> new Resp(r.statusCode(), r.body(), json));
    }

    /** Multipart {@code files} (name → bytes) to 6.1. */
    HttpRequest uploadRequest(String uf, String token, String runHeader, List<Map.Entry<String, byte[]>> files) {
        String boundary = "qaBoundary" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try {
            for (Map.Entry<String, byte[]> file : files) {
                body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\"" + file.getKey()
                        + "\"\r\nContent-Type: application/zip\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                body.write(file.getValue());
                body.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url("/integrations/state-portal/" + uf + "/imports")))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (runHeader != null) {
            b.header("X-Taxify-Collection-Run", runHeader);
        }
        return b.build();
    }

    Resp upload(String uf, String token, String runHeader, List<Map.Entry<String, byte[]>> files) throws Exception {
        HttpResponse<String> response = http.send(uploadRequest(uf, token, runHeader, files),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(response.statusCode(), response.body(), json);
    }

    Resp upload(String token, byte[] zip) throws Exception {
        return upload("PE", token, null, List.of(Map.entry("downloadNotas_20261203.zip", zip)));
    }

    /** The manual upload of today (another origin, as if the SIEG had brought it). */
    Resp manual(String token, String companyId, byte[] xml) throws Exception {
        String boundary = "qaManual" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"pacote.zip\"\r\n"
                + "Content-Type: application/zip\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(xml);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/integrations/xmls/importar?companyId=" + companyId)))
                .header("Authorization", "Bearer " + token).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(response.statusCode(), response.body(), json);
    }

    String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((prefix + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        Resp resp = post("/auth", null, "{\"auth\":\"" + auth + "\"}");
        assertThat(resp.status()).as("login " + login + ": " + resp.raw()).isEqualTo(200);
        return resp.body().get("token").asText();
    }

    // ------------------------------------------------------------------ data

    String firm(String name) {
        String id = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now,
                name + " " + prefix);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, now);
        firms.add(id);
        return id;
    }

    String plan(String firm, PlanServiceEnum... services) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano QA', ?)",
                id, Timestamp.valueOf(LocalDateTime.now()), firm);
        for (PlanServiceEnum service : services) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    String company(String firm, String plan, String cnpj, String name, String uf) {
        cnpjs.add(cnpj);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')",
                document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, ?)", id, now, firm, document, name, uf);
        if (plan != null) {
            jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                            + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                    Date.valueOf(LocalDate.now().minusYears(1)), Date.valueOf(LocalDate.now().plusYears(1)), id, plan);
        }
        return id;
    }

    String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')",
                document, now, digits(11));
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, prefix + login, "Pessoa Ficticia " + login, login + "." + prefix + "@exemplo.test",
                encoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    void portfolio(String user, String company) {
        jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'MEMBER', 0, ?, 'qa')", user, company, Timestamp.valueOf(LocalDateTime.now()));
    }

    void cleanUp() {
        firms.forEach(this::removeFirm);
        firms.clear();
    }

    private void removeFirm(String firm) {
        for (String table : List.of("state_portal_collector_tokens", "state_portal_imports", "state_portal_coverage",
                "state_portal_linked_companies", "state_portal_linked_sync", "state_portal_collection_runs",
                "state_portal_collector_daily", "state_portal_collection_days", "state_portal_session_telemetry")) {
            jdbc.update("DELETE FROM " + table + " WHERE accounting_firm_id = ?", firm);
        }
        for (String company : jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm)) {
            for (String document : jdbc.queryForList("SELECT id FROM fiscal_documents WHERE company_id = ?", String.class, company)) {
                for (String table : List.of("fiscal_document_sources", "fiscal_document_items", "fiscal_document_events")) {
                    try {
                        jdbc.update("DELETE FROM " + table + " WHERE document_id = ?", document);
                    } catch (RuntimeException ignored) {
                        // a table without document_id
                    }
                }
            }
            for (String table : List.of("fiscal_document_events", "fiscal_documents", "capture_stage_status", "capture_period_counts",
                    "fiscal_xml_sync_control", "subscriptions", "users_companies")) {
                try {
                    jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", company);
                } catch (RuntimeException ignored) {
                    // a table without company_id
                }
            }
        }
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
        }
        jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firm);
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> user : users) {
            for (String table : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings",
                    "password_reset_tokens", "user_access_profiles", "users_companies")) {
                try {
                    jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", user.get("id"));
                } catch (RuntimeException ignored) {
                    // a table without user_id
                }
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

    /** A valid fictitious CNPJ (random root, branch 0001). */
    static String cnpj() {
        String base = digits(8) + "0001";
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
        StringBuilder b = new StringBuilder();
        b.append(1 + RANDOM.nextInt(9));
        while (b.length() < length) {
            b.append(RANDOM.nextInt(10));
        }
        return b.toString();
    }

    static List<Map.Entry<String, byte[]>> files(Object... nameAndBytes) {
        List<Map.Entry<String, byte[]>> list = new ArrayList<>();
        for (int i = 0; i < nameAndBytes.length; i += 2) {
            list.add(Map.entry((String) nameAndBytes[i], (byte[]) nameAndBytes[i + 1]));
        }
        return list;
    }
}
