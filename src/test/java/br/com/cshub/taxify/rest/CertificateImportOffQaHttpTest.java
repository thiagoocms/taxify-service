package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** QA: chave desligada (padrao) responde 404 em tudo menos /settings; e, ligada sem CERT_ENCRYPTION_KEY, 409 nas duas rotas. */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class CertificateImportOffQaHttpTest {

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder encoder;
    @Autowired
    private br.com.cshub.taxify.config.CertificateImportProperties props;
    @Autowired
    private br.com.cshub.taxify.common.SecretCipher cipher;
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void disabledIs404ExceptSettingsAndEnabledWithoutKeyIs409() throws Exception {
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"), "local only");
        String firm = UUID.randomUUID().toString();
        String doc = UUID.randomUUID().toString();
        String user = UUID.randomUUID().toString();
        String login = "qaoff" + Integer.toHexString(new java.util.Random().nextInt(0xffffff));
        Timestamp now = Timestamp.valueOf(LocalDateTime.of(2026, 12, 2, 10, 0));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Off QA')", firm, now);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date) VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), firm, now);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', '52998224725', 'CPF')", doc, now);
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login, name, email, password) VALUES (?, 0, ?, 'qa', 'ADMIN', ?, ?, ?, 'Pessoa Off', 'off@exemplo.test', ?)", user, now, firm, doc, login, encoder.encode("SenhaDeTeste2026"));
        try {
            String token = json.readTree(send("POST", "/auth", "{\"auth\":\"" + Base64.getEncoder().encodeToString((login + ":SenhaDeTeste2026").getBytes(StandardCharsets.UTF_8)) + "\"}", null).body()).get("token").asText();
            // desligada (padrao)
            HttpResponse<String> settings = send("GET", "/certificate-imports/settings", null, token);
            assertThat(settings.statusCode()).isEqualTo(200);
            assertThat(json.readTree(settings.body()).get("enabled").asBoolean()).isFalse();
            for (String[] r : new String[][]{{"POST", "/certificate-imports/preview"}, {"POST", "/certificate-imports"}, {"GET", "/certificate-imports"},
                    {"POST", "/certificate-imports/" + UUID.randomUUID() + "/items"}, {"POST", "/certificate-imports/" + UUID.randomUUID() + "/finish"}}) {
                HttpResponse<String> resp = send(r[0], r[1], r[0].equals("POST") ? "{\"items\":[]}" : null, token);
                assertThat(resp.statusCode()).as(r[0] + " " + r[1]).isEqualTo(404);
                assertThat(json.readTree(resp.body()).get("code").asText()).isEqualTo("error.generic.not.found");
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM certificate_import_batches WHERE accounting_firm_id = ?", Integer.class, firm)).isZero();
            // ligada, sem chave de cifra no teste (nenhum taxify.secrets.key neste contexto)
            props.setEnabled(true);
            try {
                System.out.println("QA-CIPHER configured=" + cipher.isConfigured());
                HttpResponse<String> s2 = send("GET", "/certificate-imports/settings", null, token);
                System.out.println("QA-SETTINGS " + s2.body());
                if (!cipher.isConfigured()) {
                    assertThat(json.readTree(s2.body()).get("encryptionConfigured").asBoolean()).isFalse();
                    HttpResponse<String> p = send("POST", "/certificate-imports/preview", "{\"items\":[{\"ref\":1,\"contentBase64\":\"AA==\",\"password\":\"\"}]}", token);
                    assertThat(p.statusCode()).isEqualTo(409);
                    assertThat(json.readTree(p.body()).get("code").asText()).isEqualTo("error.certificate.import.encryption.key.missing");
                    HttpResponse<String> st = send("POST", "/certificate-imports", "{\"expectedFiles\":1}", token);
                    assertThat(st.statusCode()).isEqualTo(409);
                } else {
                    System.out.println("QA-CIPHER ja configurada neste ambiente: 409 nao exercitado aqui");
                }
            } finally {
                props.setEnabled(false);
            }
        } finally {
            jdbc.update("DELETE FROM users WHERE id = ?", user);
            jdbc.update("DELETE FROM documents WHERE id = ?", doc);
            jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        }
    }

    private HttpResponse<String> send(String method, String path, String body, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path)).header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
