package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.integration.mail.MailMessage;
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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The contracting request with the checkout off (spec 2026-11-29, CC-RN-02 to CC-RN-04) on the local MySQL: CA-02b,
 * CA-02c, CA-03, CA-04, CA-05, CT-04, CT-05, CT-06, {@code GET /billing-taxify} and the console of requests. E-mails
 * are kept in memory; no gateway exists to be called. Fictitious firms, CNPJ and amounts.
 */
@TaxifySpringBootTest
@Import(PlanCatalogItConfig.class)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=" + PlanCatalogItConfig.CSADMIN,
        "taxify.platform.firm-id=" + PlanCatalogItConfig.PLATFORM_FIRM,
        PlanCatalogItConfig.PROPERTY_SALES
})
class ContactRequestIntegrationTest {

    private static final String BILLING = BASE + "/billing-taxify";
    private static final String CONSOLE = BASE + "/platform/billing/contact-requests";
    private static final String PLANS = PlatformPlanIntegrationTest.PLANS;
    private static final String CNPJ = "11222333000181";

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
    private PlanCatalogItConfig.RecordingMailSender mail;

    private ReformItSupport it;
    private String csadmin;
    private String adminA;
    private String fiscalA;
    private String adminB;
    private String adminSuspended;
    private String firmA;
    private String planFixed;
    private String planOther;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, PlanCatalogItConfig.NOW, "itcr");
        it.assumeLocalDatabase();
        clock.set(PlanCatalogItConfig.NOW);
        PlanCatalogItConfig.cleanCatalog(jdbc);
        it.removeFirm(PlanCatalogItConfig.PLATFORM_FIRM);
        it.rawFirm(PlanCatalogItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(PlanCatalogItConfig.PLATFORM_FIRM, PlanCatalogItConfig.CSADMIN, "ADMIN", null);
        firmA = it.firm("Contábil Exemplo Ltda", "BLOCKED");
        jdbc.update("UPDATE firm_subscriptions SET blocked_reason = 'TRIAL_EXPIRED' WHERE accounting_firm_id = ?", firmA);
        jdbc.update("UPDATE accounting_firms SET document_number = ?, billing_email = 'financeiro@exemplo.test' WHERE id = ?",
                CNPJ, firmA);
        String firmB = it.firm("Contábil Exemplo B", "TRIAL");
        String suspended = it.firm("Contábil Suspenso", "SUSPENDED");
        it.user(firmA, "admin.a", "ADMIN", null);
        it.user(firmA, "fiscal.a", "EMPLOYEE", "FISCAL");
        it.user(firmB, "admin.b", "ADMIN", null);
        it.user(suspended, "admin.s", "ADMIN", null);
        it.company(firmA, "Empresa Fictícia 1", ReformItSupport.randomCnpj(), null);
        csadmin = it.token(PlanCatalogItConfig.CSADMIN);
        adminA = it.token("admin.a");
        fiscalA = it.token("fiscal.a");
        adminB = it.token("admin.b");
        adminSuspended = it.token("admin.s");
        planFixed = publishedPlan("FAIXA-TESTE", "PUBLIC", PlatformPlanVersionIntegrationTest.FIXED_123_45);
        planOther = publishedPlan("OUTRO", "PUBLIC", null);
        mail.sent.clear();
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

    /** CA-03 / CT-04: a blocked firm asks; 1 open request with version and quote, the event and 1 e-mail without CNPJ. */
    @Test
    void aBlockedFirmAsksAndTheCsHubIsTold() throws Exception {
        JsonNode answer = it.ok(request(planFixed, "MONTHLY"), adminA);

        assertThat(answer.get("alreadyOpen").asBoolean()).isFalse();
        assertThat(answer.get("createdAt").asText()).startsWith("2026-12-10T10:00:00");
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM billing_contact_requests WHERE id = ?", answer.get("id").asText());
        assertThat(row.get("status")).isEqualTo("OPEN");
        assertThat(row.get("open_firm_id")).isEqualTo(firmA);
        assertThat(row.get("firm_status")).isEqualTo("BLOCKED");
        assertThat(row.get("cycle")).isEqualTo("MONTHLY");
        assertThat((BigDecimal) row.get("quoted_amount")).isEqualByComparingTo("123.45");
        assertThat(row.get("plan_version_id")).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_subscription_events WHERE accounting_firm_id = ?"
                + " AND type = 'CONTACT_REQUESTED'", Integer.class, firmA)).isEqualTo(1);

        assertThat(mail.sent).hasSize(1);
        MailMessage message = mail.sent.getFirst();
        assertThat(message.to()).containsExactly(PlanCatalogItConfig.SALES_EMAIL);
        assertThat(message.subject()).isEqualTo("Pedido de contratação do Taxify");
        assertThat(message.body()).contains("Contábil Exemplo Ltda").contains("Plano FAIXA-TESTE").contains("somente leitura")
                .contains("/plataforma/pedidos-contratacao");
        assertThat(message.body()).doesNotContain(CNPJ).doesNotContain("123").doesNotContain("financeiro@exemplo.test");
        assertThat(messages()).contains("billing.contact.requested firm=" + firmA + " plan=" + planFixed);
        assertThat(messages()).noneMatch(m -> m.contains(CNPJ) || m.contains("@exemplo.test") || m.contains("123.45"));

        // the read-only firm still gets 403 on a real write (F1-RN-08)
        MvcResult write = it.call(post(BASE + "/companies").contentType(MediaType.APPLICATION_JSON).content("{}"), adminA);
        assertThat(it.code(write)).isEqualTo("error.firm.access.blocked");
    }

    /** CA-04: asking again with another plan updates the open request and sends no new e-mail. */
    @Test
    void askingAgainUpdatesTheOpenRequest() throws Exception {
        String first = it.ok(request(planFixed, "ANNUAL"), adminA).get("id").asText();
        clock.set(PlanCatalogItConfig.NOW.plusMinutes(5));
        JsonNode again = it.ok(request(planOther, null), adminA);

        assertThat(again.get("alreadyOpen").asBoolean()).isTrue();
        assertThat(again.get("id").asText()).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT platform_plan_id FROM billing_contact_requests WHERE id = ?", String.class, first))
                .isEqualTo(planOther);
        assertThat(jdbc.queryForObject("SELECT cycle FROM billing_contact_requests WHERE id = ?", String.class, first))
                .isEqualTo("MONTHLY");
        assertThat(jdbc.queryForObject("SELECT quoted_amount FROM billing_contact_requests WHERE id = ?", BigDecimal.class, first))
                .as("TO_DEFINE: no amount").isNull();
        assertThat(mail.sent).hasSize(1);
        assertThat(mail.sent.getFirst().body()).contains("anual");
    }

    /** CA-02b: a request made on v1 keeps v1 and its quote after v2 is published. */
    @Test
    void theRequestKeepsItsVersion() throws Exception {
        String id = it.ok(request(planFixed, "ANNUAL"), adminA).get("id").asText();
        String v1 = jdbc.queryForObject("SELECT plan_version_id FROM billing_contact_requests WHERE id = ?", String.class, id);

        clock.set(PlanCatalogItConfig.NOW.plusMinutes(1));
        String v2 = it.ok(post(PLANS + "/" + planFixed + "/versions"), csadmin).get("id").asText();
        it.ok(PlatformPlanVersionIntegrationTest.putVersion(planFixed, v2,
                PlatformPlanVersionIntegrationTest.FIXED_123_45.replace("123.45", "200.00")), csadmin);
        it.ok(PlatformPlanVersionIntegrationTest.publish(planFixed, v2, "Reajuste fictício"), csadmin);

        assertThat(jdbc.queryForObject("SELECT plan_version_id FROM billing_contact_requests WHERE id = ?", String.class, id))
                .isEqualTo(v1);
        // 123,45 × 12 × 0,90 = 1.333,26
        assertThat(jdbc.queryForObject("SELECT quoted_amount FROM billing_contact_requests WHERE id = ?", BigDecimal.class, id))
                .isEqualByComparingTo("1333.26");
    }

    /** CA-05 and CA-02c: FISCAL 403; SUSPENDED 409; another firm's private plan 404; no annual 400. */
    @Test
    void refusals() throws Exception {
        expectError(request(planFixed, null), fiscalA, 403, "error.billing.admin.only");
        expectError(request(planFixed, null), adminSuspended, 409, "error.billing.firm.suspended");
        expectError(request(planOther, "ANNUAL"), adminA, 400, "error.billing.plan.unavailable");

        String privatePlan = publishedPlan("PROPOSTA-A", "PRIVATE", null);
        it.ok(put(PLANS + "/" + privatePlan + "/firms").contentType(MediaType.APPLICATION_JSON)
                .content("{\"firmIds\":[\"" + firmA + "\"]}"), csadmin);
        expectError(request(privatePlan, null), adminB, 404, "error.billing.plan.not.found");
        expectError(request(java.util.UUID.randomUUID().toString(), null), adminB, 404, "error.billing.plan.not.found");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM billing_contact_requests", Integer.class)).isZero();
        assertThat(mail.sent).isEmpty();

        // without a plan ("quero conversar") is a valid request
        JsonNode talk = it.ok(post(BILLING + "/contact-request").contentType(MediaType.APPLICATION_JSON).content("{}"), adminB);
        assertThat(talk.get("alreadyOpen").asBoolean()).isFalse();
        assertThat(mail.sent.getFirst().body()).contains("nenhum (quer conversar com a CS Hub)");
    }

    /** CT-05: two requests of the same firm at the same time - 1 open row, one alreadyOpen, 1 e-mail. */
    @Test
    void twoRequestsAtOnce() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<JsonNode>> calls = new ArrayList<>();
        try {
            for (int i = 0; i < 2; i++) {
                calls.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                        return it.ok(request(planFixed, "MONTHLY"), adminA);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, pool));
            }
            start.countDown();
            List<Boolean> alreadyOpen = new ArrayList<>();
            for (CompletableFuture<JsonNode> call : calls) {
                alreadyOpen.add(call.get().get("alreadyOpen").asBoolean());
            }
            assertThat(alreadyOpen).containsExactlyInAnyOrder(true, false);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM billing_contact_requests WHERE accounting_firm_id = ?",
                Integer.class, firmA)).isEqualTo(1);
        assertThat(mail.sent).hasSize(1);
    }

    /** GET /billing-taxify: the situation, the masked data, the open request and who may contract. */
    @Test
    void theFirmSituation() throws Exception {
        JsonNode before = it.ok(get(BILLING), adminA);
        assertThat(before.get("firmStatus").asText()).isEqualTo("BLOCKED");
        assertThat(before.get("readOnly").asBoolean()).isTrue();
        assertThat(before.get("blockedReason").asText()).isEqualTo("TRIAL_EXPIRED");
        assertThat(before.get("isAdmin").asBoolean()).isTrue();
        assertThat(before.get("canSubscribe").asBoolean()).isTrue();
        assertThat(before.get("checkoutEnabled").asBoolean()).isFalse();
        assertThat(before.get("methods")).isEmpty();
        assertThat(before.get("subscription").isNull()).isTrue();
        assertThat(before.get("openContactRequest").isNull()).isTrue();
        JsonNode data = before.get("billingData");
        assertThat(data.get("documentNumberMasked").asText()).isEqualTo("11.***.***/****-81");
        assertThat(data.get("billingEmail").asText()).isEqualTo("financeiro@exemplo.test");
        assertThat(data.get("contactPhoneMasked").isNull()).isTrue();
        assertThat(data.get("missing")).extracting(JsonNode::asText).containsExactly("contactPhone");

        String id = it.ok(request(planFixed, "MONTHLY"), adminA).get("id").asText();
        JsonNode after = it.ok(get(BILLING), fiscalA);
        assertThat(after.get("isAdmin").asBoolean()).isFalse();
        assertThat(after.get("canSubscribe").asBoolean()).isFalse();
        assertThat(after.get("openContactRequest").get("id").asText()).isEqualTo(id);
        assertThat(after.get("openContactRequest").get("planId").asText()).isEqualTo(planFixed);
        assertThat(it.ok(get(BILLING), adminSuspended).get("canSubscribe").asBoolean()).isFalse();
    }

    /** Console (CC-RN-22) and CT-06: list, handle with a note, and the release closes the open request. */
    @Test
    void theConsoleHandlesAndTheReleaseCloses() throws Exception {
        String a = it.ok(request(planFixed, "MONTHLY"), adminA).get("id").asText();
        clock.set(PlanCatalogItConfig.NOW.plusMinutes(1));
        String b = it.ok(post(BILLING + "/contact-request").contentType(MediaType.APPLICATION_JSON).content("{}"), adminB)
                .get("id").asText();

        JsonNode page = it.ok(get(CONSOLE).param("status", "OPEN"), csadmin);
        assertThat(page.get("content")).extracting(r -> r.get("id").asText()).containsExactly(b, a);
        JsonNode rowA = page.get("content").get(1);
        assertThat(rowA.get("firmName").asText()).startsWith("Contábil Exemplo Ltda");
        assertThat(rowA.get("planName").asText()).isEqualTo("Plano FAIXA-TESTE");
        assertThat(rowA.get("requestedBy").asText()).startsWith("Pessoa admin.a");
        assertThat(rowA.get("firmStatus").asText()).isEqualTo("BLOCKED");
        assertThat(status(it.call(get(CONSOLE), adminA))).isEqualTo(403);

        expectError(post(CONSOLE + "/" + b + "/handle").contentType(MediaType.APPLICATION_JSON)
                .content("{\"note\":\"" + "x".repeat(301) + "\"}"), csadmin, 400, "error.platform.contact.request.note.invalid");
        JsonNode handled = it.ok(post(CONSOLE + "/" + b + "/handle").contentType(MediaType.APPLICATION_JSON)
                .content("{\"note\":\"Liguei e combinei a proposta\"}"), csadmin);
        assertThat(handled.get("status").asText()).isEqualTo("HANDLED");
        assertThat(handled.get("handledBy").asText()).isEqualTo(PlanCatalogItConfig.CSADMIN);
        assertThat(handled.get("note").asText()).isEqualTo("Liguei e combinei a proposta");
        expectError(post(CONSOLE + "/" + java.util.UUID.randomUUID() + "/handle"), csadmin, 404,
                "error.platform.contact.request.not.found");

        // CT-06: releasing firm A closes its open request
        it.ok(post(BASE + "/platform/firms/" + firmA + "/access/release").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Contratou\"}"), csadmin);
        Map<String, Object> closed = jdbc.queryForMap("SELECT status, open_firm_id, handled_by FROM billing_contact_requests WHERE id = ?", a);
        assertThat(closed.get("status")).isEqualTo("HANDLED");
        assertThat(closed.get("open_firm_id")).isNull();
        assertThat(closed.get("handled_by")).isEqualTo(PlanCatalogItConfig.CSADMIN);
        assertThat(it.ok(get(CONSOLE).param("status", "OPEN"), csadmin).get("content")).isEmpty();
        assertThat(it.ok(get(CONSOLE), csadmin).get("totalElements").asInt()).isEqualTo(2);
    }

    // ------------------------------------------------------------------ helpers

    private MockHttpServletRequestBuilder request(String planId, String cycle) {
        String body = "{\"planId\":\"" + planId + "\"" + (cycle == null ? "" : ",\"cycle\":\"" + cycle + "\"") + "}";
        return post(BILLING + "/contact-request").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private String publishedPlan(String code, String visibility, String terms) throws Exception {
        JsonNode plan = it.ok(post(PLANS).contentType(MediaType.APPLICATION_JSON)
                .content(PlatformPlanIntegrationTest.planBody(code, "Plano " + code, visibility)), csadmin);
        String planId = plan.get("id").asText();
        String v1 = plan.get("versions").get(0).get("id").asText();
        if (terms != null) {
            it.ok(PlatformPlanVersionIntegrationTest.putVersion(planId, v1, terms), csadmin);
        }
        it.ok(PlatformPlanVersionIntegrationTest.publish(planId, v1, "Vitrine de teste"), csadmin);
        return planId;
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
