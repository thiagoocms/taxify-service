package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The Taxify plan catalog in the console (spec 2026-11-29, CC-RN-01, 01a, 01e) end to end on the local MySQL: create
 * with the v1 DRAFT, unique code, edit with one event per kind of change, private firms, delete, the closed list of
 * modules, the history and the access (platform admin only). Fictitious plans and firms, removed after each test.
 */
@TaxifySpringBootTest
@Import(PlanCatalogItConfig.class)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=" + PlanCatalogItConfig.CSADMIN,
        "taxify.platform.firm-id=" + PlanCatalogItConfig.PLATFORM_FIRM,
        PlanCatalogItConfig.PROPERTY_SALES
})
class PlatformPlanIntegrationTest {

    static final String PLANS = BASE + "/platform/plans";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private MutableClock clock;

    private ReformItSupport it;
    private String csadmin;
    private String firmAdmin;
    private String firmA;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, PlanCatalogItConfig.NOW, "itcc");
        it.assumeLocalDatabase();
        clock.set(PlanCatalogItConfig.NOW);
        PlanCatalogItConfig.cleanCatalog(jdbc);
        it.removeFirm(PlanCatalogItConfig.PLATFORM_FIRM);
        it.rawFirm(PlanCatalogItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(PlanCatalogItConfig.PLATFORM_FIRM, PlanCatalogItConfig.CSADMIN, "ADMIN", null);
        firmA = it.firm("Contábil Exemplo A", "TRIAL");
        it.user(firmA, "admin", "ADMIN", null);
        csadmin = it.token(PlanCatalogItConfig.CSADMIN);
        firmAdmin = it.token("admin");
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(logs);
        PlanCatalogItConfig.cleanCatalog(jdbc);
        it.removeAll();
        it.removeFirm(PlanCatalogItConfig.PLATFORM_FIRM);
    }

    // ================================================================== CC-RN-01: plan

    @Test
    void createsThePlanWithAnEmptyDraftV1() throws Exception {
        JsonNode plan = it.ok(post(PLANS).contentType(MediaType.APPLICATION_JSON)
                .content(planBody(" faixa-teste ", "Faixa Teste", "PUBLIC")), csadmin);

        assertThat(plan.get("code").asText()).isEqualTo("FAIXA-TESTE");
        assertThat(plan.get("active").asBoolean()).isTrue();
        assertThat(plan.get("firmIds")).isEmpty();
        assertThat(plan.get("versions")).hasSize(1);
        JsonNode v1 = plan.get("versions").get(0);
        assertThat(v1.get("number").asInt()).isEqualTo(1);
        assertThat(v1.get("status").asText()).isEqualTo("DRAFT");
        assertThat(v1.get("priceStatus").asText()).isEqualTo("TO_DEFINE");
        assertThat(v1.get("pricingModel").asText()).isEqualTo("FIXED");
        assertThat(v1.get("monthlyAmount").isNull()).isTrue();
        assertThat(v1.get("tiers")).isEmpty();
        assertThat(v1.get("modules")).isEmpty();

        JsonNode list = it.ok(get(PLANS), csadmin);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("publishedVersion").isNull()).isTrue();
        assertThat(list.get(0).get("draftVersion").get("number").asInt()).isEqualTo(1);
        assertThat(list.get(0).get("subscriptionsCount").asLong()).isZero();
        assertThat(list.get(0).get("privateFirmsCount").asInt()).isZero();
        assertThat(messages()).anyMatch(m -> m.startsWith("platform.plan.changed plan=" + plan.get("id").asText()
                + " version=null type=PLAN_CREATED"));
    }

    @Test
    void theCodeIsUniqueValidAndImmutable() throws Exception {
        JsonNode plan = it.ok(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody("BASICO", "Básico", "PUBLIC")), csadmin);

        expectError(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody("basico", "Outro", "PUBLIC")),
                409, "error.platform.plan.code.exists");
        MvcResult badCode = it.call(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody("com espaço", "X", "PUBLIC")), csadmin);
        assertThat(status(badCode)).isEqualTo(400);
        assertThat(it.code(badCode)).isEqualTo("error.platform.plan.invalid");
        assertThat(it.body(badCode).get("invalidField").asText()).isEqualTo("code");
        MvcResult noName = it.call(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody("SEM-NOME", " ", "PUBLIC")), csadmin);
        assertThat(it.body(noName).get("invalidField").asText()).isEqualTo("name");

        JsonNode updated = it.ok(put(PLANS + "/" + plan.get("id").asText()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"OUTRO\",\"name\":\"Básico novo\",\"displayOrder\":2,\"visibility\":\"PUBLIC\",\"active\":true}"), csadmin);
        assertThat(updated.get("code").asText()).isEqualTo("BASICO");
        assertThat(updated.get("name").asText()).isEqualTo("Básico novo");
    }

    /** CC-RN-01e: one event per kind of change, with before, after and the actor. */
    @Test
    void editingWritesOneEventPerKindOfChange() throws Exception {
        String id = createPlan("EDITA", "Edita");
        clock.set(PlanCatalogItConfig.NOW.plusMinutes(1));
        it.ok(put(PLANS + "/" + id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Editado\",\"description\":\"Fictício\",\"displayOrder\":5,\"visibility\":\"PRIVATE\",\"active\":false}"), csadmin);
        // the same body again: nothing changed, no event
        it.ok(put(PLANS + "/" + id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Editado\",\"description\":\"Fictício\",\"displayOrder\":5,\"visibility\":\"PRIVATE\",\"active\":false}"), csadmin);

        JsonNode history = it.ok(get(PLANS + "/" + id + "/history"), csadmin).get("content");
        assertThat(history).extracting(event -> event.get("type").asText())
                .containsExactly("DEACTIVATED", "VISIBILITY_CHANGED", "PLAN_UPDATED", "PLAN_CREATED");
        JsonNode updated = history.get(2);
        assertThat(updated.get("actor").asText()).isEqualTo(PlanCatalogItConfig.CSADMIN);
        assertThat(updated.get("before").get("name").asText()).isEqualTo("Edita");
        assertThat(updated.get("after").get("name").asText()).isEqualTo("Editado");
        assertThat(updated.get("createdAt").asText()).startsWith("2026-12-10T10:01:00");

        JsonNode list = it.ok(get(PLANS).param("active", "false").param("visibility", "PRIVATE"), csadmin);
        assertThat(list).hasSize(1);
        assertThat(it.ok(get(PLANS).param("active", "true"), csadmin)).isEmpty();
    }

    @Test
    void privateFirmsAreAWholeListOfExistingFirms() throws Exception {
        String id = createPlan("PRIVADO", "Privado");
        String firmB = it.firm("Contábil Exemplo B", "TRIAL");

        MvcResult unknown = it.call(put(PLANS + "/" + id + "/firms").contentType(MediaType.APPLICATION_JSON)
                .content("{\"firmIds\":[\"" + firmA + "\",\"" + UUID.randomUUID() + "\"]}"), csadmin);
        assertThat(status(unknown)).isEqualTo(400);
        assertThat(it.code(unknown)).isEqualTo("error.platform.plan.firm.invalid");
        assertThat(count("SELECT COUNT(*) FROM platform_plan_firms")).isZero();
        clock.set(PlanCatalogItConfig.NOW.plusSeconds(30));

        JsonNode saved = it.ok(put(PLANS + "/" + id + "/firms").contentType(MediaType.APPLICATION_JSON)
                .content("{\"firmIds\":[\"" + firmA + "\",\"" + firmB + "\",\"" + firmA + "\"]}"), csadmin);
        assertThat(saved.get("firmIds")).hasSize(2);
        assertThat(it.ok(get(PLANS), csadmin).get(0).get("privateFirmsCount").asInt()).isEqualTo(2);
        clock.set(PlanCatalogItConfig.NOW.plusMinutes(1));
        it.ok(put(PLANS + "/" + id + "/firms").contentType(MediaType.APPLICATION_JSON)
                .content("{\"firmIds\":[\"" + firmB + "\"]}"), csadmin);
        assertThat(it.ok(get(PLANS + "/" + id), csadmin).get("firmIds")).extracting(JsonNode::asText).containsExactly(firmB);

        JsonNode history = it.ok(get(PLANS + "/" + id + "/history"), csadmin).get("content");
        assertThat(history).extracting(event -> event.get("type").asText())
                .containsExactly("PRIVATE_FIRMS_CHANGED", "PRIVATE_FIRMS_CHANGED", "PLAN_CREATED");
        assertThat(history.get(0).get("after").get("firmIds")).extracting(JsonNode::asText).containsExactly(firmB);
    }

    @Test
    void deleteIsSoftAndLeavesTheTrail() throws Exception {
        String id = createPlan("APAGA", "Apaga");
        clock.set(PlanCatalogItConfig.NOW.plusMinutes(1));

        it.ok(delete(PLANS + "/" + id), csadmin);

        assertThat(it.ok(get(PLANS), csadmin)).isEmpty();
        expectError(get(PLANS + "/" + id), 404, "error.platform.plan.not.found");
        assertThat(count("SELECT COUNT(*) FROM platform_plans WHERE id = '" + id + "' AND deleted = 1")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT type FROM platform_plan_events WHERE platform_plan_id = ? ORDER BY created_date DESC LIMIT 1",
                String.class, id)).isEqualTo("PLAN_DELETED");
        // a deleted plan keeps its code
        expectError(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody("APAGA", "De novo", "PUBLIC")),
                409, "error.platform.plan.code.exists");
    }

    /** CC-RN-01a: the closed list, limits and modules - REPORTS and MULTI_USER_ACCESS are not in it. */
    @Test
    void theModulesAreTheClosedEnum() throws Exception {
        JsonNode modules = it.ok(get(PLANS + "/modules"), csadmin);

        assertThat(modules).extracting(m -> m.get("code").asText()).containsExactly("MAX_COMPANIES", "MAX_USERS",
                "FISCAL_XML_IMPORT", "SIEG_INTEGRATION", "SEFAZ_INTEGRATION", "SEFAZ_MANIFESTATION",
                "NFSE_NATIONAL_INTEGRATION", "INVOICE_AUDIT");
        assertThat(modules.get(0).get("kind").asText()).isEqualTo("LIMIT");
        assertThat(modules.get(3).get("kind").asText()).isEqualTo("MODULE");
        assertThat(modules).allSatisfy(m -> assertThat(m.get("label").asText()).isNotBlank());
    }

    /** F1-RN-15: the console is the platform admin's only - a firm's ADMIN gets 403. */
    @Test
    void onlyThePlatformAdmin() throws Exception {
        String id = createPlan("ACESSO", "Acesso");
        for (MockHttpServletRequestBuilder request : List.of(get(PLANS), get(PLANS + "/modules"), get(PLANS + "/" + id),
                get(PLANS + "/" + id + "/history"),
                post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody("X1", "X", "PUBLIC")),
                put(PLANS + "/" + id).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"X\",\"visibility\":\"PUBLIC\"}"),
                put(PLANS + "/" + id + "/firms").contentType(MediaType.APPLICATION_JSON).content("{\"firmIds\":[]}"),
                delete(PLANS + "/" + id))) {
            assertThat(status(it.call(request, firmAdmin))).as(request.toString()).isEqualTo(403);
        }
        assertThat(count("SELECT COUNT(*) FROM platform_plans WHERE deleted = 0")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ helpers

    String createPlan(String code, String name) throws Exception {
        return it.ok(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody(code, name, "PUBLIC")), csadmin)
                .get("id").asText();
    }

    static String planBody(String code, String name, String visibility) {
        return "{\"code\":\"" + code + "\",\"name\":\"" + name + "\",\"description\":\"Plano fictício de teste\","
                + "\"displayOrder\":1,\"visibility\":\"" + visibility + "\"}";
    }

    private void expectError(MockHttpServletRequestBuilder request, int expectedStatus, String code) throws Exception {
        MvcResult result = it.call(request, csadmin);
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(expectedStatus);
        assertThat(it.code(result)).isEqualTo(code);
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
