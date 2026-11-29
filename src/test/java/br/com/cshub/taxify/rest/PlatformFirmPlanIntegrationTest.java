package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.service.firmaccess.PlanLimitService;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The firm's plan (spec 2026-11-29-vinculo-escritorio-plano) on the local MySQL: CA-VP-01 to 04, 07 to 12, 14, 15, 17,
 * 18 and CT-VP-14, 15, 16, 23, 24, 26, 28, 29. Fictitious firms, plans and amounts; nothing external is called.
 */
@TaxifySpringBootTest
@Import(PlanCatalogItConfig.class)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=" + PlanCatalogItConfig.CSADMIN,
        "taxify.platform.firm-id=" + PlanCatalogItConfig.PLATFORM_FIRM,
        PlanCatalogItConfig.PROPERTY_SALES
})
class PlatformFirmPlanIntegrationTest {

    private static final String FIRMS = BASE + "/platform/firms";
    private static final String PLANS = PlatformPlanIntegrationTest.PLANS;
    /** "Fixo Teste": R$ 123,45, max 10 companies, annual 10%. */
    private static final String FIXO_TESTE = PlatformPlanVersionIntegrationTest.FIXED_123_45;
    /** "Fixo Maior": R$ 234,56, max 30 companies and 5 users, annual 10%. */
    private static final String FIXO_MAIOR = "{\"priceStatus\":\"PROVISIONAL\",\"pricingModel\":\"FIXED\",\"monthlyAmount\":234.56,"
            + "\"annualEnabled\":true,\"annualDiscountPercent\":10,\"limits\":{\"maxCompanies\":30,\"maxUsers\":5},"
            + "\"modules\":[\"SIEG_INTEGRATION\"]}";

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
    @Autowired
    private SaasProperties saasProperties;
    @Autowired
    private PlanLimitService planLimitService;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private ReformItSupport it;
    private String csadmin;
    private String adminA;
    private String fiscalA;
    private String firmA;
    private String firmTrial;
    private String fixoTeste;
    private String fixoTesteV1;
    private String fixoMaior;
    private String fixoMaiorV1;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, PlanCatalogItConfig.NOW, "itvp");
        it.assumeLocalDatabase();
        clock.set(PlanCatalogItConfig.NOW);
        PlanCatalogItConfig.cleanCatalog(jdbc);
        it.removeFirm(PlanCatalogItConfig.PLATFORM_FIRM);
        it.rawFirm(PlanCatalogItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(PlanCatalogItConfig.PLATFORM_FIRM, PlanCatalogItConfig.CSADMIN, "ADMIN", null);
        firmA = it.firm("Contábil Exemplo Ltda", "ACTIVE");
        firmTrial = it.firm("Contábil Exemplo Teste", "TRIAL");
        jdbc.update("UPDATE firm_subscriptions SET trial_ends_on = '2026-12-20' WHERE accounting_firm_id = ?", firmTrial);
        it.user(firmA, "admin.a", "ADMIN", null);
        it.user(firmA, "fiscal.a", "EMPLOYEE", "FISCAL");
        for (int i = 0; i < 3; i++) {
            it.company(firmA, "Empresa Fictícia " + i, ReformItSupport.randomCnpj(), null);
        }
        csadmin = it.token(PlanCatalogItConfig.CSADMIN);
        adminA = it.token("admin.a");
        fiscalA = it.token("fiscal.a");
        String[] fixed = publishedPlan("FIXO-TESTE", "Fixo Teste", "PUBLIC", FIXO_TESTE);
        fixoTeste = fixed[0];
        fixoTesteV1 = fixed[1];
        String[] bigger = publishedPlan("FIXO-MAIOR", "Fixo Maior", "PUBLIC", FIXO_MAIOR);
        fixoMaior = bigger[0];
        fixoMaiorV1 = bigger[1];
        saasProperties.setPlanLimitsEnforced(false);
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(logs);
        saasProperties.setPlanLimitsEnforced(false);
        PlanCatalogItConfig.cleanCatalog(jdbc);
        it.removeAll();
        it.removeFirm(PlanCatalogItConfig.PLATFORM_FIRM);
    }

    /** CA-VP-01 / CT-VP-29: the first assignment - snapshot, memory, INITIAL, the event, the copy and the catalog's count. */
    @Test
    void theFirstAssignment() throws Exception {
        JsonNode answer = it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, "MONTHLY", null, null, "Negociado pelo comercial")),
                csadmin);

        JsonNode current = answer.get("current");
        assertThat(answer.get("previous").isNull()).isTrue();
        assertThat(current.get("kind").asText()).isEqualTo("INITIAL");
        assertThat(current.get("direction").isNull()).isTrue();
        assertThat(new BigDecimal(current.get("cycleAmount").asText())).isEqualByComparingTo("123.45");
        assertThat(current.get("planName").asText()).isEqualTo("Fixo Teste");
        assertThat(current.get("versionNumber").asInt()).isEqualTo(1);
        assertThat(current.get("priceStatus").asText()).isEqualTo("PROVISIONAL");
        assertThat(current.get("limits").get("maxCompanies").asInt()).isEqualTo(10);
        assertThat(current.get("companiesCounted").asInt()).isEqualTo(3);
        assertThat(current.get("usersCounted").asInt()).isEqualTo(2);
        assertThat(current.get("startsOn").asText()).isEqualTo("2026-12-10");
        assertThat(current.get("memory").get(0).asText()).isEqualTo("Plano Fixo Teste, versão 1 (preço provisório).");
        assertThat(current.get("modules").get(0).get("code").asText()).isEqualTo("FISCAL_XML_IMPORT");
        assertThat(current.get("createdBy").asText()).contains(PlanCatalogItConfig.CSADMIN);
        String id = current.get("id").asText();

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM firm_plan_assignments WHERE id = ?", id);
        assertThat(row.get("current_firm_id")).isEqualTo(firmA);
        assertThat((BigDecimal) row.get("cycle_amount")).isEqualByComparingTo("123.45");
        assertThat(row.get("modules")).isEqualTo("FISCAL_XML_IMPORT,SIEG_INTEGRATION");
        assertThat(jdbc.queryForObject("SELECT platform_plan_id FROM firm_subscriptions WHERE accounting_firm_id = ?",
                String.class, firmA)).isEqualTo(fixoTeste);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_subscription_events WHERE accounting_firm_id = ?"
                + " AND type = 'PLAN_ASSIGNED'", Integer.class, firmA)).isEqualTo(1);

        JsonNode view = it.ok(get(FIRMS + "/" + firmA + "/plan"), csadmin);
        assertThat(view.get("current").get("id").asText()).isEqualTo(id);
        assertThat(view.get("assignable").asBoolean()).isTrue();
        assertThat(view.get("usage").get("companiesInUse").asInt()).isEqualTo(3);
        assertThat(view.get("limitsEnforced").asBoolean()).isFalse();

        // CT-VP-29: the catalog counts it and refuses the deletion
        JsonNode catalog = it.ok(get(PLANS), csadmin);
        for (JsonNode plan : catalog) {
            if (plan.get("id").asText().equals(fixoTeste)) {
                assertThat(plan.get("subscriptionsCount").asInt()).isEqualTo(1);
            }
        }
        expectError(delete(PLANS + "/" + fixoTeste), csadmin, 409, "error.platform.plan.in.use");

        // VP-RN-09 logs: ids and counts, never the amount, the note or a name
        assertThat(messages()).anyMatch(m -> m.startsWith("platform.firm.plan.assigned firm=" + firmA + " assignment=" + id));
        assertThat(messages()).noneMatch(m -> m.contains("123.45") || m.contains("comercial") || m.contains("Contábil")
                || m.contains("Fixo Teste"));
    }

    /** CA-VP-02 / CT-VP-24: TRIAL - PUT is 409 status; the release with a plan releases and assigns; an invalid plan writes nothing. */
    @Test
    void aTrialFirmIsAssignedByTheRelease() throws Exception {
        MvcResult refused = it.call(assign(firmTrial, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin);
        assertThat(status(refused)).isEqualTo(409);
        assertThat(it.code(refused)).isEqualTo("error.platform.plan.assignment.status");
        assertThat(it.body(refused).get("firmStatus").asText()).isEqualTo("TRIAL");

        // CT-VP-24: a version that is not the published one - 409 and the firm stays in TRIAL
        MvcResult stale = it.call(release(firmTrial, body(fixoTeste, UUID.randomUUID().toString(), null, null, null, null)), csadmin);
        assertThat(it.code(stale)).isEqualTo("error.platform.plan.assignment.version.changed");
        assertThat(jdbc.queryForObject("SELECT status FROM firm_subscriptions WHERE accounting_firm_id = ?", String.class,
                firmTrial)).isEqualTo("TRIAL");
        assertThat(assignments(firmTrial)).isZero();

        JsonNode released = it.ok(release(firmTrial, body(fixoTeste, fixoTesteV1, "ANNUAL", null, null, null)), csadmin);
        assertThat(released.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(released.get("currentPlan").get("planName").asText()).isEqualTo("Fixo Teste");
        assertThat(released.get("currentPlan").get("cycle").asText()).isEqualTo("ANNUAL");
        assertThat(new BigDecimal(released.get("plan").get("current").get("cycleAmount").asText())).isEqualByComparingTo("1333.26");
        assertThat(released.get("plan").get("current").get("id").asText()).isEqualTo(currentId(firmTrial));
        assertThat(jdbc.queryForList("SELECT type FROM firm_subscription_events WHERE accounting_firm_id = ?"
                + " ORDER BY created_date", String.class, firmTrial)).contains("RELEASED", "PLAN_ASSIGNED");
    }

    /** CA-VP-03 / CA-VP-06: v2 published after the screen loaded v1 - 409 with v2; the assignment on v1 stays as it was. */
    @Test
    void aNewerVersionIsAConflictAndTheAssignmentKeepsItsVersion() throws Exception {
        it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin);
        clock.set(PlanCatalogItConfig.NOW.plusMinutes(1));
        String v2 = it.ok(post(PLANS + "/" + fixoTeste + "/versions"), csadmin).get("id").asText();
        it.ok(PlatformPlanVersionIntegrationTest.putVersion(fixoTeste, v2, FIXO_TESTE.replace("123.45", "200.00")
                .replace("\"maxCompanies\":10", "\"maxCompanies\":50")), csadmin);
        it.ok(PlatformPlanVersionIntegrationTest.publish(fixoTeste, v2, "Reajuste fictício"), csadmin);

        JsonNode view = it.ok(get(FIRMS + "/" + firmA + "/plan"), csadmin);
        assertThat(view.get("current").get("versionNumber").asInt()).isEqualTo(1);
        assertThat(new BigDecimal(view.get("current").get("cycleAmount").asText())).isEqualByComparingTo("123.45");
        assertThat(view.get("current").get("limits").get("maxCompanies").asInt()).isEqualTo(10);

        String currentId = view.get("current").get("id").asText();
        MvcResult changed = it.call(assign(firmA, body(fixoTeste, fixoTesteV1, "ANNUAL", null, currentId, "Troca de ciclo")), csadmin);
        assertThat(status(changed)).isEqualTo(409);
        assertThat(it.code(changed)).isEqualTo("error.platform.plan.assignment.version.changed");
        assertThat(it.body(changed).get("currentVersionId").asText()).isEqualTo(v2);
        assertThat(it.body(changed).get("currentVersionNumber").asInt()).isEqualTo(2);
        assertThat(assignments(firmA)).isEqualTo(1);

        // the explicit migration (P-CC-16): VERSION_MIGRATION, UP
        JsonNode migrated = it.ok(assign(firmA, body(fixoTeste, v2, null, null, currentId, "Migração para a v2")), csadmin);
        assertThat(migrated.get("current").get("kind").asText()).isEqualTo("VERSION_MIGRATION");
        assertThat(migrated.get("current").get("direction").asText()).isEqualTo("UP");
    }

    /** CA-VP-04 / CT-VP-25: a private plan not offered to the firm is 400 plan.unavailable. */
    @Test
    void anotherFirmsPrivatePlanIsUnavailable() throws Exception {
        String[] privatePlan = publishedPlan("PRIVADO", "Privado Teste", "PRIVATE", FIXO_TESTE);
        expectError(assign(firmA, body(privatePlan[0], privatePlan[1], null, null, null, null)), csadmin, 400,
                "error.platform.plan.assignment.plan.unavailable");
        expectError(quote(firmA, body(privatePlan[0], privatePlan[1], null, null, null, null)), csadmin, 400,
                "error.platform.plan.assignment.plan.unavailable");
    }

    /** CA-VP-07 / CT-VP-11 / CT-VP-14 / CT-VP-15: a change - reason required, the previous one closed, history newest first. */
    @Test
    void aChangeClosesThePreviousOne() throws Exception {
        String first = it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin)
                .get("current").get("id").asText();
        expectError(assign(firmA, body(fixoMaior, fixoMaiorV1, null, null, first, null)), csadmin, 400,
                "error.platform.reason.required");
        expectError(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, first, "Nada muda")), csadmin, 409,
                "error.platform.plan.assignment.unchanged");

        clock.set(PlanCatalogItConfig.NOW.plusMinutes(1));
        String later = "{\"planId\":\"" + fixoMaior + "\",\"planVersionId\":\"" + fixoMaiorV1 + "\",\"startsOn\":\"2026-12-15\","
                + "\"expectedCurrentAssignmentId\":\"" + first + "\",\"reason\":\"Upgrade fictício\"}";
        JsonNode changed = it.ok(put(FIRMS + "/" + firmA + "/plan").contentType(MediaType.APPLICATION_JSON).content(later), csadmin);
        assertThat(changed.get("current").get("kind").asText()).isEqualTo("PLAN_CHANGE");
        assertThat(changed.get("current").get("direction").asText()).isEqualTo("UP");
        assertThat(changed.get("previous").get("endReason").asText()).isEqualTo("REPLACED");
        assertThat(changed.get("previous").get("endsOn").asText()).isEqualTo("2026-12-14");

        // the closed row kept every other column (only ended_at, ends_on, end_reason and the version changed)
        Map<String, Object> closed = jdbc.queryForMap("SELECT * FROM firm_plan_assignments WHERE id = ?", first);
        assertThat(closed.get("current_firm_id")).isNull();
        assertThat((BigDecimal) closed.get("cycle_amount")).isEqualByComparingTo("123.45");
        assertThat(closed.get("plan_name")).isEqualTo("Fixo Teste");
        assertThat(closed.get("kind")).isEqualTo("INITIAL");

        JsonNode history = it.ok(get(FIRMS + "/" + firmA + "/plan/history"), csadmin);
        assertThat(history.get("content")).hasSize(2);
        assertThat(history.get("content").get(0).get("planName").asText()).isEqualTo("Fixo Maior");
        assertThat(history.get("content").get(1).get("id").asText()).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT platform_plan_id FROM firm_subscriptions WHERE accounting_firm_id = ?",
                String.class, firmA)).isEqualTo(fixoMaior);
        assertThat(jdbc.queryForObject("SELECT reason FROM firm_subscription_events WHERE accounting_firm_id = ?"
                + " AND type = 'PLAN_CHANGED'", String.class, firmA)).isEqualTo("Upgrade fictício");
    }

    /** CA-VP-08 / CT-VP-16: two admins change the same firm at once - one writes, the other gets 409 stale; 1 current. */
    @Test
    void twoChangesAtOnce() throws Exception {
        String first = it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin)
                .get("current").get("id").asText();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<MvcResult>> calls = new ArrayList<>();
        try {
            for (String cycle : List.of("ANNUAL", "ANNUAL")) {
                calls.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                        return it.call(assign(firmA, body(fixoTeste, fixoTesteV1, cycle, null, first, "Troca simultânea")), csadmin);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, pool));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            List<String> codes = new ArrayList<>();
            for (CompletableFuture<MvcResult> call : calls) {
                MvcResult result = call.join();
                statuses.add(status(result));
                codes.add(it.code(result));
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            assertThat(codes).contains("error.platform.plan.assignment.stale");
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_plan_assignments WHERE current_firm_id = ?", Integer.class,
                firmA)).isEqualTo(1);
        assertThat(assignments(firmA)).isEqualTo(2);
    }

    /** VP-RN-01 / V91_16: the unique generated column refuses a second current row of a firm; a closed one is free. */
    @Test
    void theDatabaseKeepsOneCurrentAssignment() throws Exception {
        String first = it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin)
                .get("current").get("id").asText();
        String columns = String.join(", ", jdbc.queryForList("SELECT column_name FROM information_schema.columns"
                + " WHERE table_schema = DATABASE() AND table_name = 'firm_plan_assignments' AND column_name NOT IN"
                + " ('id', 'current_firm_id') ORDER BY ordinal_position", String.class));
        String copy = "INSERT INTO firm_plan_assignments (id, " + columns + ") SELECT ?, " + columns
                + " FROM firm_plan_assignments WHERE id = ?";
        assertThatThrownBy(() -> jdbc.update(copy, UUID.randomUUID().toString(), first))
                .isInstanceOf(DataIntegrityViolationException.class);
        // the same row already closed (ended_at filled) takes no current slot: the history may grow freely
        String closedCopy = "INSERT INTO firm_plan_assignments (id, " + columns + ") SELECT ?, "
                + columns.replace("ended_at", "NOW(6)") + " FROM firm_plan_assignments WHERE id = ?";
        jdbc.update(closedCopy, UUID.randomUUID().toString(), first);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_plan_assignments WHERE current_firm_id = ?", Integer.class,
                firmA)).isEqualTo(1);
        assertThat(assignments(firmA)).isEqualTo(2);
    }

    /** CA-VP-09 / CA-VP-10 / CT-VP-20: above the limit - 409 without the acknowledgement; the key decides the next company. */
    @Test
    void aboveTheLimit() throws Exception {
        for (int i = 3; i < 11; i++) {
            it.company(firmA, "Empresa Fictícia " + i, ReformItSupport.randomCnpj(), null);
        }
        MvcResult over = it.call(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin);
        assertThat(status(over)).isEqualTo(409);
        assertThat(it.code(over)).isEqualTo("error.platform.plan.assignment.over.limit");
        assertThat(it.body(over).get("companiesInUse").asInt()).isEqualTo(11);
        assertThat(it.body(over).get("maxCompanies").asInt()).isEqualTo(10);
        assertThat(assignments(firmA)).isZero();

        JsonNode warned = it.ok(quote(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin);
        assertThat(warned.get("quote").get("id").isNull()).isTrue();
        assertThat(warned.get("warnings").get("overLimit").get("companiesInUse").asInt()).isEqualTo(11);
        assertThat(warned.get("warnings").get("versionChanged").asBoolean()).isFalse();

        String ack = "{\"planId\":\"" + fixoTeste + "\",\"planVersionId\":\"" + fixoTesteV1 + "\",\"acknowledgeOverLimit\":true}";
        JsonNode assigned = it.ok(put(FIRMS + "/" + firmA + "/plan").contentType(MediaType.APPLICATION_JSON).content(ack), csadmin);
        assertThat(assigned.get("current").get("overLimitAtAssignment").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM companies WHERE accounting_firm_id = ? AND deleted = 0"
                + " AND (active IS NULL OR active = 1)", Integer.class, firmA)).as("nothing inactivated").isEqualTo(11);
        assertThat(it.ok(get(FIRMS + "/" + firmA + "/plan"), csadmin).get("overLimit").get("companies").asBoolean()).isTrue();

        // the key off: the company passes and the log says what would have blocked
        slot(firmA);
        assertThat(messages()).contains("plan.limit.would.block firm=" + firmA + " kind=COMPANY limit=10 inUse=11");
        // the key on: 409 with limitSource PLAN and the plan's text
        saasProperties.setPlanLimitsEnforced(true);
        assertThatThrownBy(() -> slot(firmA)).isInstanceOfSatisfying(ConflictException.class, e -> {
            assertThat(e.getCode()).isEqualTo("error.plan.limit.companies");
            assertThat(e.getExtras()).containsEntry("limitSource", "PLAN").containsEntry("limit", 10).containsEntry("inUse", 11L)
                    .containsEntry("planName", "Fixo Teste");
        });
        // the firm's screen gets the plan's limits
        JsonNode access = it.ok(get(BASE + "/firm-access"), adminA);
        assertThat(access.get("limits").get("limitSource").asText()).isEqualTo("PLAN");
        assertThat(access.get("limits").get("maxUsers").isNull()).isTrue();
        assertThat(access.get("limits").get("limitsEnforced").asBoolean()).isTrue();
    }

    /** CA-VP-11: ACTIVE without a plan has no limit; the exempt firm is never assigned. */
    @Test
    void noPlanNoLimitAndTheExemptFirm() throws Exception {
        saasProperties.setPlanLimitsEnforced(true);
        slot(firmA);
        // no plan: no limits object, and the key comes anyway
        JsonNode access = it.ok(get(BASE + "/firm-access"), adminA);
        assertThat(access.get("limits").isNull()).isTrue();
        assertThat(access.get("planLimitsEnforced").asBoolean()).isTrue();
        expectError(assign(PlanCatalogItConfig.PLATFORM_FIRM, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin,
                409, "error.platform.plan.assignment.exempt");
        assertThat(it.ok(get(FIRMS + "/" + PlanCatalogItConfig.PLATFORM_FIRM + "/plan"), csadmin)
                .get("notAssignableReason").asText()).isEqualTo("error.platform.plan.assignment.exempt");
    }

    /** CA-VP-12 / CT-VP-23 / end: suspend keeps it; convert-to-trial and cancel end it; the end needs a reason. */
    @Test
    void theAccessActionsAndTheEnd() throws Exception {
        String first = it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin)
                .get("current").get("id").asText();
        it.ok(action(firmA, "suspend", "{\"reason\":\"Teste fictício\"}"), csadmin);
        assertThat(currentId(firmA)).isEqualTo(first);
        it.ok(action(firmA, "reactivate", "{}"), csadmin);
        it.ok(action(firmA, "release", "{}"), csadmin);
        assertThat(currentId(firmA)).as("release without a plan keeps it").isEqualTo(first);

        it.ok(action(firmA, "convert-to-trial", "{}"), csadmin);
        assertThat(currentId(firmA)).isNull();
        assertThat(jdbc.queryForObject("SELECT end_reason FROM firm_plan_assignments WHERE id = ?", String.class, first))
                .isEqualTo("CONVERTED_TO_TRIAL");
        assertThat(jdbc.queryForObject("SELECT platform_plan_id FROM firm_subscriptions WHERE accounting_firm_id = ?",
                String.class, firmA)).isNull();

        clock.set(PlanCatalogItConfig.NOW.plusMinutes(1));
        it.ok(release(firmA, body(fixoMaior, fixoMaiorV1, null, null, null, null)), csadmin);
        String second = currentId(firmA);
        expectError(end(firmA, "{\"expectedCurrentAssignmentId\":\"" + second + "\"}"), csadmin, 400,
                "error.platform.reason.required");
        expectError(end(firmA, "{\"reason\":\"Fim\",\"expectedCurrentAssignmentId\":\"" + first + "\"}"), csadmin, 409,
                "error.platform.plan.assignment.stale");
        JsonNode ended = it.ok(end(firmA, "{\"reason\":\"Fim fictício\",\"expectedCurrentAssignmentId\":\"" + second + "\"}"),
                csadmin);
        assertThat(ended.get("ended").get("endReason").asText()).isEqualTo("ENDED");
        expectError(end(firmA, "{\"reason\":\"De novo\"}"), csadmin, 409, "error.platform.plan.assignment.none");

        clock.set(PlanCatalogItConfig.NOW.plusMinutes(2));
        it.ok(release(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin);
        it.ok(action(firmA, "cancel", "{\"reason\":\"Cancelamento fictício\"}"), csadmin);
        assertThat(currentId(firmA)).isNull();
        assertThat(jdbc.queryForList("SELECT end_reason FROM firm_plan_assignments WHERE accounting_firm_id = ?"
                + " ORDER BY recorded_at", String.class, firmA)).containsExactly("CONVERTED_TO_TRIAL", "ENDED", "CANCELED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_subscription_events WHERE accounting_firm_id = ?"
                + " AND type = 'PLAN_ENDED'", Integer.class, firmA)).isEqualTo(3);
    }

    /** CA-VP-14 / CA-VP-17 / CT-VP-26: the firm sees its own plan (FISCAL without amounts); the console is 403 for it. */
    @Test
    void theFirmsScreen() throws Exception {
        it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, "ANNUAL", null, null, "Observação interna")), csadmin);

        JsonNode admin = it.ok(get(BASE + "/billing-taxify"), adminA).get("currentPlan");
        assertThat(admin.get("planName").asText()).isEqualTo("Fixo Teste");
        assertThat(admin.get("cycle").asText()).isEqualTo("ANNUAL");
        assertThat(new BigDecimal(admin.get("cycleAmount").asText())).isEqualByComparingTo("1333.26");
        assertThat(new BigDecimal(admin.get("monthlyEquivalent").asText())).isEqualByComparingTo("111.11");
        assertThat(admin.get("memory").size()).isEqualTo(5);
        assertThat(admin.get("usage").get("companiesInUse").asInt()).isEqualTo(3);
        assertThat(admin.toString()).doesNotContain("Observação interna");

        JsonNode fiscal = it.ok(get(BASE + "/billing-taxify"), fiscalA).get("currentPlan");
        assertThat(fiscal.get("planName").asText()).isEqualTo("Fixo Teste");
        assertThat(fiscal.get("limits").get("maxCompanies").asInt()).isEqualTo(10);
        for (String field : List.of("cycleAmount", "monthlyAmount", "monthlyEquivalent", "memory")) {
            assertThat(fiscal.get(field).isNull()).as(field).isTrue();
        }

        JsonNode cards = it.ok(get(BASE + "/billing-taxify/plans"), adminA).get("plans");
        for (JsonNode card : cards) {
            assertThat(card.get("current").asBoolean()).isEqualTo(card.get("id").asText().equals(fixoTeste));
            assertThat(card.get("versionId").asText()).isEqualTo(card.get("id").asText().equals(fixoTeste) ? fixoTesteV1 : fixoMaiorV1);
        }
        JsonNode preview = it.ok(get(PLANS + "/preview").param("firmId", firmA), csadmin).get("plans");
        assertThat(preview.findValuesAsString("versionId")).contains(fixoTesteV1, fixoMaiorV1);

        for (String route : List.of("/plan", "/plan/history")) {
            MvcResult denied = it.call(get(FIRMS + "/" + firmA + route), adminA);
            assertThat(status(denied)).isEqualTo(403);
            assertThat(it.body(denied).has("current")).isFalse();
        }
        assertThat(status(it.call(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), adminA))).isEqualTo(403);
    }

    /** CA-VP-15: assigning from a contracting request closes it; another firm's request is 400. */
    @Test
    void fromAContractingRequest() throws Exception {
        String requestId = it.ok(post(BASE + "/billing-taxify/contact-request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":\"" + fixoTeste + "\",\"cycle\":\"ANNUAL\"}"), adminA).get("id").asText();
        // the console's row has the plan, the version and the amount quoted when it was asked (VP-RN-17)
        JsonNode row = it.ok(get(BASE + "/platform/billing/contact-requests"), csadmin).get("content").get(0);
        assertThat(row.get("planId").asText()).isEqualTo(fixoTeste);
        assertThat(row.get("planVersionId").asText()).isEqualTo(fixoTesteV1);
        assertThat(row.get("planVersionNumber").asInt()).isEqualTo(1);
        assertThat(new BigDecimal(row.get("quotedAmount").asText())).isEqualByComparingTo("1333.26");
        String otherFirm = it.firm("Contábil Exemplo B", "ACTIVE");
        expectError(assign(otherFirm, body(fixoTeste, fixoTesteV1, null, null, null, null).replace("}",
                ",\"contactRequestId\":\"" + requestId + "\"}")), csadmin, 400, "error.platform.plan.assignment.request.invalid");

        it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, "ANNUAL", null, null, null).replace("}",
                ",\"contactRequestId\":\"" + requestId + "\"}")), csadmin);
        Map<String, Object> request = jdbc.queryForMap("SELECT status, note, open_firm_id FROM billing_contact_requests WHERE id = ?",
                requestId);
        assertThat(request.get("status")).isEqualTo("HANDLED");
        assertThat(request.get("note")).isEqualTo("Plano vinculado");
        assertThat(request.get("open_firm_id")).isNull();
    }

    /** CT-VP-28: the list's column and filter - NONE, ANY and a plan id. */
    @Test
    void theListsColumnAndFilter() throws Exception {
        it.ok(assign(firmA, body(fixoTeste, fixoTesteV1, null, null, null, null)), csadmin);

        JsonNode none = it.ok(get(FIRMS).param("plan", "NONE").param("q", "itvp"), csadmin).get("content");
        assertThat(ids(none)).contains(firmTrial).doesNotContain(firmA);
        JsonNode any = it.ok(get(FIRMS).param("plan", "ANY").param("q", "itvp"), csadmin).get("content");
        assertThat(ids(any)).containsExactly(firmA);
        assertThat(any.get(0).get("currentPlan").get("planName").asText()).isEqualTo("Fixo Teste");
        assertThat(any.get(0).get("currentPlan").get("cycle").asText()).isEqualTo("MONTHLY");
        assertThat(any.get(0).get("currentPlan").get("overLimit").asBoolean()).isFalse();
        assertThat(any.get(0).has("plan")).isFalse();
        assertThat(ids(it.ok(get(FIRMS).param("plan", fixoMaior).param("q", "itvp"), csadmin).get("content"))).isEmpty();
        expectError(get(FIRMS).param("plan", "talvez"), csadmin, 400, "error.generic.bad.request");
    }

    // ------------------------------------------------------------------ helpers

    private void slot(String firm) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                planLimitService.assertCompanySlot(UUID.fromString(firm)));
    }

    private String[] publishedPlan(String code, String name, String visibility, String terms) throws Exception {
        JsonNode plan = it.ok(post(PLANS).contentType(MediaType.APPLICATION_JSON)
                .content(PlatformPlanIntegrationTest.planBody(code, name, visibility)), csadmin);
        String planId = plan.get("id").asText();
        String v1 = plan.get("versions").get(0).get("id").asText();
        it.ok(PlatformPlanVersionIntegrationTest.putVersion(planId, v1, terms), csadmin);
        it.ok(PlatformPlanVersionIntegrationTest.publish(planId, v1, "Catálogo de teste"), csadmin);
        return new String[]{planId, v1};
    }

    private static String body(String planId, String versionId, String cycle, Integer tier, String expected, String note) {
        StringBuilder body = new StringBuilder("{\"planId\":\"").append(planId).append("\",\"planVersionId\":\"").append(versionId)
                .append('"');
        if (cycle != null) {
            body.append(",\"cycle\":\"").append(cycle).append('"');
        }
        if (tier != null) {
            body.append(",\"tierFromCompanies\":").append(tier);
        }
        if (expected != null) {
            body.append(",\"expectedCurrentAssignmentId\":\"").append(expected).append("\",\"reason\":\"")
                    .append(note == null ? "" : note).append('"');
        } else if (note != null) {
            body.append(",\"note\":\"").append(note).append('"');
        }
        return body.append('}').toString();
    }

    private static MockHttpServletRequestBuilder assign(String firm, String body) {
        return put(FIRMS + "/" + firm + "/plan").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder quote(String firm, String body) {
        return post(FIRMS + "/" + firm + "/plan/quote").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder end(String firm, String body) {
        return post(FIRMS + "/" + firm + "/plan/end").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder release(String firm, String planBody) {
        return action(firm, "release", "{\"plan\":" + planBody + "}");
    }

    private static MockHttpServletRequestBuilder action(String firm, String action, String body) {
        return post(FIRMS + "/" + firm + "/access/" + action).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private int assignments(String firm) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM firm_plan_assignments WHERE accounting_firm_id = ?",
                Integer.class, firm);
        return count == null ? 0 : count;
    }

    private String currentId(String firm) {
        List<String> ids = jdbc.queryForList("SELECT id FROM firm_plan_assignments WHERE current_firm_id = ?", String.class, firm);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private static List<String> ids(JsonNode rows) {
        List<String> ids = new ArrayList<>();
        rows.forEach(row -> ids.add(row.get("id").asText()));
        return ids;
    }

    private void expectError(MockHttpServletRequestBuilder request, String token, int expectedStatus, String code) throws Exception {
        MvcResult result = it.call(request, token);
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(expectedStatus);
        assertThat(it.code(result)).isEqualTo(code);
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
