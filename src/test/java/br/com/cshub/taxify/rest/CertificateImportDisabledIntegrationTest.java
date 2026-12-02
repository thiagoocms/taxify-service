package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** CI-RN-01 / CA-01 / CT-36: with {@code TAXIFY_CERTIFICATE_IMPORT_ENABLED} at its default every route but /settings is 404. */
@TaxifySpringBootTest
class CertificateImportDisabledIntegrationTest {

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
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, LocalDateTime.of(2026, 12, 2, 10, 0), "itcd");
        it.assumeLocalDatabase();
        it.user(it.firm("Escritório Exemplo", "ACTIVE"), "admin", "ADMIN", null);
        admin = it.token("admin");
    }

    @AfterEach
    void tearDown() {
        it.removeAll();
    }

    @Test
    void everyRouteButTheSettingsIsNotFound() throws Exception {
        assertThat(it.ok(get(BASE + "/certificate-imports/settings"), admin).get("enabled").asBoolean()).isFalse();

        var preview = it.call(post(BASE + "/certificate-imports/preview").contentType(MediaType.APPLICATION_JSON).content("{\"items\":[]}"), admin);
        assertThat(status(preview)).isEqualTo(404);
        assertThat(it.code(preview)).isEqualTo("error.generic.not.found");
        assertThat(status(it.call(get(BASE + "/certificate-imports"), admin))).isEqualTo(404);
        assertThat(status(it.call(post(BASE + "/certificate-imports").contentType(MediaType.APPLICATION_JSON).content("{\"expectedFiles\":1}"), admin)))
                .isEqualTo(404);
    }
}
