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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * CA-18 (FM-RN-18): with {@code TAXIFY_MONTH_CLOSING_ENABLED} at its default ({@code false}) every route of the phase answers
 * 404 {@code error.feature.not.available}, the menu flag of the session is off and no pendency is generated. The platform
 * console that registers the catalog is not behind it.
 */
@TaxifySpringBootTest
class MonthClosingDisabledIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 15, 10, 0);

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
    private String company;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itmd");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        it.user(firm, "admin", "ADMIN", null);
        company = it.company(firm, "Empresa Exemplo Ltda", ReformItSupport.cnpj("11222333", "0001"), "SIMPLES_NACIONAL");
        admin = it.token("admin");
    }

    @AfterEach
    void tearDown() {
        it.removeAll();
    }

    @Test
    void ca18_everyRouteOfThePhaseAnswers404WhileTheFeatureIsOff() throws Exception {
        assertNotAvailable(get(BASE + "/fiscal/month-closing"));
        assertNotAvailable(get(BASE + "/fiscal/month-closing/" + company));
        assertNotAvailable(put(BASE + "/fiscal/month-closing/" + company + "/obligations/PGDAS_D").param("competence", "2026-11")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"DONE\"}"));
        assertNotAvailable(get(BASE + "/companies/" + company + "/obligation-settings"));
        assertNotAvailable(put(BASE + "/companies/" + company + "/obligation-settings")
                .contentType(MediaType.APPLICATION_JSON).content("{\"obligationCode\":\"PGDAS_D\",\"mode\":\"ALWAYS\"}"));
        assertNotAvailable(get(BASE + "/obligation-types"));
    }

    @Test
    void theSessionFeatureMapSaysItIsOff() throws Exception {
        assertThat(it.ok(get(BASE + "/features/me"), admin).toString()).contains("\"taxify.fiscal.month-closing-board\":false");
    }

    private void assertNotAvailable(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        MvcResult result = it.call(request, admin);
        assertThat(status(result)).as(request.toString()).isEqualTo(404);
        assertThat(it.code(result)).isEqualTo("error.feature.not.available");
    }
}
