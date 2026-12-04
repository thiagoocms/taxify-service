package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.rest.StatePortalQaSupport.Resp;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static br.com.cshub.taxify.rest.StatePortalQaSupport.files;
import static br.com.cshub.taxify.rest.StatePortalQaSupport.key;
import static br.com.cshub.taxify.rest.StatePortalQaSupport.note;
import static br.com.cshub.taxify.rest.StatePortalQaSupport.zip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA da spec 2026-12-04, CA-PES-01 e CA-PES-14 com a configuracao de producao (todas as chaves do portal estadual no
 * padrao = desligadas), por HTTP real: as rotas novas respondem 404 {@code error.stateportal.disabled}, o painel nao tem o
 * canal STATE_PORTAL, nada e gravado. Dados ficticios; so com DB_HOST=localhost.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class StatePortalOffQaHttpTest {

    private static final String SP = "/integrations/state-portal";

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder encoder;

    private StatePortalQaSupport qa;
    private String alfa;
    private String alfaCnpj;

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        qa = new StatePortalQaSupport(jdbc, encoder, json, port, "qaspoff" + Integer.toHexString(StatePortalQaSupport.RANDOM.nextInt(0xfffff)) + ".");
        String firm = qa.firm("Escritorio QA Saidas Off");
        String plan = qa.plan(firm, PlanServiceEnum.FISCAL_XML_IMPORT);
        alfaCnpj = StatePortalQaSupport.cnpj();
        alfa = qa.company(firm, plan, alfaCnpj, "Alfa Off Ficticia Ltda", "PE");
        qa.user(firm, "admin", "ADMIN", null);
    }

    @AfterEach
    void tearDown() {
        qa.cleanUp();
    }

    @Test
    void everyRouteAnswers404DisabledAndThePanelHasNoChannel() throws Exception {
        String admin = qa.token("admin");
        Resp upload = qa.upload("PE", admin, null, files("downloadNotas_20261203.zip",
                zip(Map.of(key(alfaCnpj, "55", 1) + ".xml", note("55", alfaCnpj, null, LocalDate.now(), 1)))));
        assertThat(upload.status()).as(upload.raw()).isEqualTo(404);
        assertThat(upload.code()).isEqualTo("error.stateportal.disabled");
        String run = UUID.randomUUID().toString();
        List<Resp> calls = List.of(qa.get(SP + "/coverage", admin), qa.get(SP + "/imports", admin), qa.get(SP + "/PE/linked", admin),
                qa.post(SP + "/PE/linked/refresh", admin, null), qa.get(SP + "/PE/collection-plan", admin),
                qa.get(SP + "/collection-runs", admin), qa.post(SP + "/collection-runs/" + run + "/quota", admin, "{\"requested\":0}"),
                qa.post(SP + "/collection-runs/" + run + "/finish", admin, "{\"stopReason\":\"COMPLETED\"}"),
                qa.post(SP + "/collection-runs/" + run + "/days", admin, "{}"),
                qa.post(SP + "/collection-runs/" + run + "/missing-keys", admin, "{\"keys\":[]}"),
                qa.post(SP + "/PE/collector-token", admin, null), qa.post(SP + "/PE/session-stats", admin, "{}"),
                qa.get(SP + "/PE/session-stats/summary", admin));
        for (Resp r : calls) {
            assertThat(r.status()).as(r.raw()).isEqualTo(404);
            assertThat(r.code()).as(r.raw()).isIn("error.stateportal.disabled", "error.stateportal.collector.disabled");
        }
        assertThat(qa.get(SP + "/coverage", null).status()).as("sem token").isEqualTo(401);

        JsonNode panel = qa.get("/capture-panel", admin).body();
        JsonNode row = null;
        for (JsonNode r : panel.at("/page/content")) {
            if (r.get("companyId").asText().equals(alfa)) {
                row = r;
            }
        }
        assertThat(row).isNotNull();
        assertThat(row.at("/channels").has("STATE_PORTAL")).isFalse();
        assertThat(panel.toString()).doesNotContain("statePortal\":{").doesNotContain("STATE_PORTAL_PE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, alfa)).isZero();
    }
}
