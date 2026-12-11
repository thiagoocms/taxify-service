package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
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
import java.time.LocalDateTime;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/** CA-XES-14 por HTTP real: geral ligada, espelho desligado = formats sem XML_ESPELHO e rotas XML 404 xmlMirror.disabled. */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.dominio-export.enabled=true", "taxify.dominio-export.xml-mirror-enabled=false",
        "taxify.dominio-export.layout.species-code-nfe=36", "taxify.dominio-export.layout.situation-code-regular=0",
        "taxify.dominio-export.layout.tax-code-icms=1"})
class DominioXmlMirrorOffQaHttpTest {

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    private final HttpClient http = HttpClient.newHttpClient();
    private ReformItSupport it;

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    @Test
    void routesAre404AndSettingsOfferOnlyTxt() throws Exception {
        it = new ReformItSupport(null, json, jdbc, passwordEncoder, LocalDateTime.of(2026, 12, 10, 9, 0), "qaxo");
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"));
        String firm = it.firm("Escritorio Off", "ACTIVE");
        String company = it.company(firm, "Empresa Off Ltda", "11222333000181", null);
        it.user(firm, "admin", "ADMIN", null);
        String auth = Base64.getEncoder().encodeToString((it.login("admin") + ":" + ReformItSupport.PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> login = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/auth"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        String token = json.readTree(login.body()).get("token").asText();
        String base = "http://localhost:" + port + "/taxify-service/api/v1/dominio-exports";
        JsonNode settings = json.readTree(http.send(HttpRequest.newBuilder(URI.create(base + "/settings")).header("Authorization", "Bearer " + token).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        assertThat(settings.get("formats").toString()).isEqualTo("[\"TXT\"]");
        assertThat(settings.get("defaultFormat").asText()).isEqualTo("TXT");
        assertThat(settings.get("xmlMirrorAvailable").asBoolean()).isFalse();
        String body = "{\"companyId\":\"" + company + "\",\"dataEmissaoInicio\":\"2026-11-01\",\"dataEmissaoFim\":\"2026-11-30\"}";
        for (String route : new String[]{"/xml", "/xml/preview"}) {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + route)).header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).isEqualTo(404);
            assertThat(r.body()).contains("error.dominioExport.xmlMirror.disabled");
        }
    }
}
