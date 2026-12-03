package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** No key and the flag off (the default): 409 as before. */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.certificate-import.enabled=true", "taxify.secrets.key="})
class CertificateImportWithoutKeyOffIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private ReformItSupport it;
    private String admin;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, LocalDateTime.of(2026, 12, 2, 10, 0), "itnf");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Sem Chave Off", "ACTIVE");
        it.user(firm, "adminNf", "ADMIN", null);
        admin = it.token("adminNf");
    }

    @AfterEach
    void tearDown() {
        it.removeAll();
    }

    @Test
    void withoutTheKeyAndTheFlagOffPreviewIsStill409() throws Exception {
        JsonNode settings = it.ok(get(BASE + "/certificate-imports/settings"), admin);
        assertThat(settings.get("allowWithoutEncryptionKey").asBoolean()).isFalse();

        var item = Map.of("ref", 1, "contentBase64", "AAAA", "password", "");
        var result = it.call(post(BASE + "/certificate-imports/preview").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("items", List.of(item)))), admin);
        assertThat(status(result)).isEqualTo(409);
        assertThat(it.code(result)).isEqualTo("error.certificate.import.encryption.key.missing");
    }
}
