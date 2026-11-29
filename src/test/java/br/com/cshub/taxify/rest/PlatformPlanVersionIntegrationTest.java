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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The versions of a Taxify plan (spec 2026-11-29, CC-RN-01, 01b, 01e) on the local MySQL: edit the DRAFT, validation
 * codes, publish with a reason, immutability, the next version copied from the published one, the history in order
 * (CT-03h) and the concurrency of two admins publishing (CT-03d) or creating a version (CT-03e) at the same time.
 * Fictitious amounts only.
 */
@TaxifySpringBootTest
@Import(PlanCatalogItConfig.class)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=" + PlanCatalogItConfig.CSADMIN,
        "taxify.platform.firm-id=" + PlanCatalogItConfig.PLATFORM_FIRM,
        PlanCatalogItConfig.PROPERTY_SALES
})
class PlatformPlanVersionIntegrationTest {

    private static final String PLANS = PlatformPlanIntegrationTest.PLANS;
    static final String FIXED_123_45 = "{\"priceStatus\":\"PROVISIONAL\",\"pricingModel\":\"FIXED\",\"monthlyAmount\":123.45,"
            + "\"annualEnabled\":true,\"annualDiscountPercent\":10,\"limits\":{\"maxCompanies\":10},"
            + "\"modules\":[\"SIEG_INTEGRATION\",\"FISCAL_XML_IMPORT\"]}";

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
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, PlanCatalogItConfig.NOW, "itcv");
        it.assumeLocalDatabase();
        clock.set(PlanCatalogItConfig.NOW);
        PlanCatalogItConfig.cleanCatalog(jdbc);
        it.removeFirm(PlanCatalogItConfig.PLATFORM_FIRM);
        it.rawFirm(PlanCatalogItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(PlanCatalogItConfig.PLATFORM_FIRM, PlanCatalogItConfig.CSADMIN, "ADMIN", null);
        csadmin = it.token(PlanCatalogItConfig.CSADMIN);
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

    /** CA-02a and CT-03h: create → edit DRAFT → publish → new version → publish, with the trail in order. */
    @Test
    void publishedVersionsAreImmutableAndTheNextOneSupersedesThem() throws Exception {
        JsonNode plan = createPlan("FAIXA-TESTE");
        String planId = plan.get("id").asText();
        String v1 = plan.get("versions").get(0).get("id").asText();

        at(1);
        JsonNode edited = it.ok(putVersion(planId, v1, FIXED_123_45), csadmin);
        assertThat(edited.get("monthlyAmount").decimalValue()).isEqualByComparingTo("123.45");
        assertThat(edited.get("modules")).extracting(JsonNode::asText).containsExactly("FISCAL_XML_IMPORT", "SIEG_INTEGRATION");
        assertThat(edited.get("limits").get("maxCompanies").asInt()).isEqualTo(10);
        assertThat(edited.get("limits").get("maxUsers").isNull()).isTrue();

        expectError(post(PLANS + "/" + planId + "/versions/" + v1 + "/publish").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\" \"}"), 400, "error.platform.reason.required");
        at(2);
        JsonNode published = it.ok(publish(planId, v1, "Preço provisório para a vitrine"), csadmin);
        assertThat(published.get("status").asText()).isEqualTo("PUBLISHED");
        assertThat(published.get("publishedBy").asText()).isEqualTo(PlanCatalogItConfig.CSADMIN);
        assertThat(published.get("publishedAt").asText()).startsWith("2026-12-10T10:02:00");

        // CA-02a: the published price never changes
        expectError(putVersion(planId, v1, FIXED_123_45.replace("123.45", "150.00")), 409, "error.platform.plan.version.immutable");
        expectError(publish(planId, v1, "de novo"), 409, "error.platform.plan.version.immutable");

        at(3);
        JsonNode v2 = it.ok(post(PLANS + "/" + planId + "/versions"), csadmin);
        assertThat(v2.get("number").asInt()).isEqualTo(2);
        assertThat(v2.get("status").asText()).isEqualTo("DRAFT");
        assertThat(v2.get("monthlyAmount").decimalValue()).as("copy of the published one").isEqualByComparingTo("123.45");
        assertThat(v2.get("modules")).hasSize(2);
        expectError(post(PLANS + "/" + planId + "/versions"), 409, "error.platform.plan.draft.exists");
        String v2Id = v2.get("id").asText();
        at(4);
        it.ok(putVersion(planId, v2Id, FIXED_123_45.replace("123.45", "150.00")), csadmin);
        at(5);
        it.ok(publish(planId, v2Id, "Reajuste fictício"), csadmin);

        JsonNode detail = it.ok(get(PLANS + "/" + planId), csadmin);
        assertThat(detail.get("versions")).extracting(v -> v.get("number").asInt() + ":" + v.get("status").asText())
                .containsExactly("2:PUBLISHED", "1:SUPERSEDED");
        assertThat(detail.get("versions").get(1).get("monthlyAmount").decimalValue()).isEqualByComparingTo("123.45");
        assertThat(detail.get("versions").get(1).get("supersededAt").asText()).startsWith("2026-12-10T10:05:00");
        JsonNode row = it.ok(get(PLANS), csadmin).get(0);
        assertThat(row.get("publishedVersion").get("number").asInt()).isEqualTo(2);
        assertThat(row.get("publishedVersion").get("priceStatus").asText()).isEqualTo("PROVISIONAL");
        assertThat(row.get("draftVersion").isNull()).isTrue();

        JsonNode history = it.ok(get(PLANS + "/" + planId + "/history"), csadmin).get("content");
        assertThat(history).extracting(e -> e.get("type").asText() + "@v" + e.get("versionNumber").asText())
                .containsExactly("VERSION_PUBLISHED@v2", "VERSION_SUPERSEDED@v1", "VERSION_UPDATED@v2", "VERSION_CREATED@v2",
                        "VERSION_PUBLISHED@v1", "VERSION_UPDATED@v1", "PLAN_CREATED@v");
        assertThat(history.get(0).get("reason").asText()).isEqualTo("Reajuste fictício");
        assertThat(history.get(0).get("actor").asText()).isEqualTo(PlanCatalogItConfig.CSADMIN);
        assertThat(history.get(0).get("before").get("status").asText()).isEqualTo("DRAFT");
        assertThat(history.get(0).get("after").get("status").asText()).isEqualTo("PUBLISHED");
        assertThat(history.get(2).get("before").get("monthlyAmount").asText()).isEqualTo("123.45");
        assertThat(history.get(2).get("after").get("monthlyAmount").asText()).isEqualTo("150.00");
        assertThat(history.get(4).get("reason").asText()).isEqualTo("Preço provisório para a vitrine");
        // the log carries ids and the type only, never a value
        assertThat(messages()).anyMatch(m -> m.equals("platform.plan.changed plan=" + planId + " version=2 type=VERSION_PUBLISHED"));
        assertThat(messages()).noneMatch(m -> m.contains("123.45") || m.contains("150.00") || m.contains("Reajuste"));
    }

    /** CT-03, CT-03a, CA-02d: each refusal with its code, nothing written. */
    @Test
    void refusalsCarryTheirCodes() throws Exception {
        JsonNode plan = createPlan("VALIDA");
        String planId = plan.get("id").asText();
        String v1 = plan.get("versions").get(0).get("id").asText();

        MvcResult price = it.call(putVersion(planId, v1, FIXED_123_45.replace("123.45", "123.456")), csadmin);
        assertThat(status(price)).isEqualTo(400);
        assertThat(it.code(price)).isEqualTo("error.platform.plan.price.invalid");
        assertThat(it.body(price).get("invalidField").asText()).isEqualTo("monthlyAmount");

        MvcResult gap = it.call(putVersion(planId, v1, tiered("[{\"fromCompanies\":1,\"toCompanies\":10,\"monthlyAmount\":100},"
                + "{\"fromCompanies\":12,\"toCompanies\":null,\"monthlyAmount\":250}]", null)), csadmin);
        assertThat(it.code(gap)).isEqualTo("error.platform.plan.tiers.invalid");
        assertThat(it.body(gap).get("tier").asInt()).isEqualTo(2);
        assertThat(it.body(gap).get("fromCompanies").asInt()).isEqualTo(12);
        MvcResult openWithLimit = it.call(putVersion(planId, v1, tiered("[{\"fromCompanies\":1,\"toCompanies\":null,"
                + "\"monthlyAmount\":100}]", 50)), csadmin);
        assertThat(it.code(openWithLimit)).isEqualTo("error.platform.plan.tiers.invalid");

        for (String module : List.of("REPORTS", "MULTI_USER_ACCESS", "MAX_COMPANIES", "INVENTADO")) {
            MvcResult invalid = it.call(putVersion(planId, v1, FIXED_123_45.replace("\"SIEG_INTEGRATION\"", "\"" + module + "\"")), csadmin);
            assertThat(it.code(invalid)).as(module).isEqualTo("error.platform.plan.module.invalid");
            assertThat(it.body(invalid).get("module").asText()).isEqualTo(module);
        }
        expectError(putVersion(planId, v1, FIXED_123_45.replace("\"annualDiscountPercent\":10", "\"annualDiscountPercent\":101")),
                400, "error.platform.plan.discount.invalid");
        expectError(putVersion(planId, v1, FIXED_123_45.replace("\"maxCompanies\":10", "\"maxCompanies\":0")),
                400, "error.platform.plan.limit.invalid");
        expectError(putVersion(planId, v1, "{\"priceStatus\":\"PROVISIONAL\"}"), 400, "error.platform.plan.version.invalid");

        JsonNode other = createPlan("OUTRO");
        expectError(putVersion(other.get("id").asText(), v1, FIXED_123_45), 404, "error.platform.plan.version.not.found");

        assertThat(jdbc.queryForObject("SELECT price_status FROM platform_plan_versions WHERE id = ?", String.class, v1))
                .isEqualTo("TO_DEFINE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_plan_version_modules", Integer.class)).isZero();
    }

    /** CT-03d: two admins publish the same DRAFT at once - one publishes, the other gets 409; one PUBLISHED only. */
    @Test
    void twoPublicationsAtOnce() throws Exception {
        JsonNode plan = createPlan("CORRIDA");
        String planId = plan.get("id").asText();
        String v1 = plan.get("versions").get(0).get("id").asText();
        it.ok(putVersion(planId, v1, FIXED_123_45), csadmin);

        List<Integer> statuses = race(() -> publish(planId, v1, "Corrida"));

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_plan_versions WHERE platform_plan_id = ? AND status = 'PUBLISHED'",
                Integer.class, planId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_plan_events WHERE platform_plan_id = ? AND type = 'VERSION_PUBLISHED'",
                Integer.class, planId)).isEqualTo(1);
    }

    /** CT-03e: two admins create the next version at once - one DRAFT, the other 409 draft.exists. */
    @Test
    void twoNewVersionsAtOnce() throws Exception {
        JsonNode plan = createPlan("CORRIDA-V2");
        String planId = plan.get("id").asText();
        String v1 = plan.get("versions").get(0).get("id").asText();
        it.ok(publish(planId, v1, "Primeira"), csadmin);

        List<Integer> statuses = race(() -> post(PLANS + "/" + planId + "/versions"));

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_plan_versions WHERE platform_plan_id = ? AND status = 'DRAFT'",
                Integer.class, planId)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ helpers

    private List<Integer> race(Supplier<MockHttpServletRequestBuilder> request) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<CompletableFuture<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                calls.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                        return status(it.call(request.get(), csadmin));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, pool));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (CompletableFuture<Integer> call : calls) {
                statuses.add(call.get());
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    private JsonNode createPlan(String code) throws Exception {
        return it.ok(post(PLANS).contentType(MediaType.APPLICATION_JSON)
                .content(PlatformPlanIntegrationTest.planBody(code, "Plano " + code, "PUBLIC")), csadmin);
    }

    static MockHttpServletRequestBuilder putVersion(String planId, String versionId, String body) {
        return put(PLANS + "/" + planId + "/versions/" + versionId).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    static MockHttpServletRequestBuilder publish(String planId, String versionId, String reason) {
        return post(PLANS + "/" + planId + "/versions/" + versionId + "/publish").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + reason + "\"}");
    }

    static String tiered(String tiers, Integer maxCompanies) {
        return "{\"priceStatus\":\"FINAL\",\"pricingModel\":\"TIERED_BY_COMPANIES\",\"tiers\":" + tiers
                + ",\"annualEnabled\":true,\"annualDiscountPercent\":10,\"limits\":{\"maxCompanies\":" + maxCompanies + "},"
                + "\"modules\":[]}";
    }

    private void at(int minutes) {
        clock.set(PlanCatalogItConfig.NOW.plusMinutes(minutes));
    }

    private void expectError(MockHttpServletRequestBuilder request, int expectedStatus, String code) throws Exception {
        MvcResult result = it.call(request, csadmin);
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(expectedStatus);
        assertThat(it.code(result)).isEqualTo(code);
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
