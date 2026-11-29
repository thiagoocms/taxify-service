package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The showcase of Taxify plans (spec 2026-11-29, CC-RN-01b to 01d, CC-RN-03) on the local MySQL: CT-01, CA-01, CA-02,
 * CA-02c, CA-02e, CT-02, CT-03f, CT-03g. Fictitious plans, amounts and firms.
 */
@TaxifySpringBootTest
@Import(PlanCatalogItConfig.class)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=" + PlanCatalogItConfig.CSADMIN,
        "taxify.platform.firm-id=" + PlanCatalogItConfig.PLATFORM_FIRM,
        PlanCatalogItConfig.PROPERTY_SALES
})
class PlanShowcaseIntegrationTest {

    private static final String PLANS = PlatformPlanIntegrationTest.PLANS;
    private static final String SHOWCASE = BASE + "/billing-taxify/plans";
    static final String TIERS_CA02E = PlatformPlanVersionIntegrationTest.tiered("[{\"fromCompanies\":1,\"toCompanies\":10,"
            + "\"monthlyAmount\":100.00},{\"fromCompanies\":11,\"toCompanies\":50,\"monthlyAmount\":250.00},"
            + "{\"fromCompanies\":51,\"toCompanies\":null,\"monthlyAmount\":400.00}]", null)
            .replace("\"FINAL\"", "\"PROVISIONAL\"");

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
    private String adminA;
    private String fiscalA;
    private String adminB;
    private String firmA;
    private String firmB;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, PlanCatalogItConfig.NOW, "itcs");
        it.assumeLocalDatabase();
        clock.set(PlanCatalogItConfig.NOW);
        PlanCatalogItConfig.cleanCatalog(jdbc);
        it.removeFirm(PlanCatalogItConfig.PLATFORM_FIRM);
        it.rawFirm(PlanCatalogItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(PlanCatalogItConfig.PLATFORM_FIRM, PlanCatalogItConfig.CSADMIN, "ADMIN", null);
        firmA = it.firm("Contábil Exemplo A", "TRIAL");
        firmB = it.firm("Contábil Exemplo B", "BLOCKED");
        it.user(firmA, "admin.a", "ADMIN", null);
        it.user(firmA, "fiscal.a", "EMPLOYEE", "FISCAL");
        it.user(firmB, "admin.b", "ADMIN", null);
        it.company(firmA, "Empresa Fictícia 1", ReformItSupport.randomCnpj(), null);
        it.company(firmA, "Empresa Fictícia 2", ReformItSupport.randomCnpj(), null);
        csadmin = it.token(PlanCatalogItConfig.CSADMIN);
        adminA = it.token("admin.a");
        fiscalA = it.token("fiscal.a");
        adminB = it.token("admin.b");
    }

    @AfterEach
    void tearDown() {
        PlanCatalogItConfig.cleanCatalog(jdbc);
        it.removeAll();
        it.removeFirm(PlanCatalogItConfig.PLATFORM_FIRM);
    }

    /** CT-01: empty catalog → no plan (the screen shows "Planos em definição"). */
    @Test
    void emptyCatalog() throws Exception {
        JsonNode showcase = it.ok(get(SHOWCASE), adminA);

        assertThat(showcase.get("plans")).isEmpty();
        assertThat(showcase.get("usage").get("companiesInUse").asLong()).isEqualTo(2);
        assertThat(showcase.get("usage").get("usersInUse").asLong()).isEqualTo(2);
    }

    /** CA-01 and CA-02: published TO_DEFINE shows without quote; a draft-only plan only in the preview with drafts. */
    @Test
    void toDefineWithoutQuoteAndDraftsOnlyInThePreview() throws Exception {
        JsonNode published = plan("A-DEFINIR", "PUBLIC");
        publish(published, null);
        plan("SO-RASCUNHO", "PUBLIC");

        JsonNode plans = it.ok(get(SHOWCASE), adminA).get("plans");
        assertThat(plans).hasSize(1);
        JsonNode card = plans.get(0);
        assertThat(card.get("code").asText()).isEqualTo("A-DEFINIR");
        assertThat(card.get("priceStatus").asText()).isEqualTo("TO_DEFINE");
        assertThat(card.get("quote").isNull()).isTrue();
        assertThat(card.get("fitsUsage").asBoolean()).isTrue();
        assertThat(card.has("visibility")).as("only in the preview").isFalse();
        assertThat(it.ok(get(SHOWCASE), fiscalA).get("plans")).as("every profile sees the showcase").hasSize(1);

        JsonNode preview = it.ok(get(PLANS + "/preview").param("includeDrafts", "true"), csadmin).get("plans");
        assertThat(preview).extracting(p -> p.get("code").asText() + ":" + p.get("versionStatus").asText())
                .containsExactlyInAnyOrder("A-DEFINIR:PUBLISHED", "SO-RASCUNHO:DRAFT");
        assertThat(it.ok(get(PLANS + "/preview"), csadmin).get("plans")).hasSize(1);
    }

    /** CA-02e and CT-02: 37 companies in the tiers 1-10/11-50/51+ with 10%; fixed 123,45 → 1.333,26 per year. */
    @Test
    void quotesWithTheirMemory() throws Exception {
        JsonNode tiered = plan("FAIXAS", "PUBLIC");
        publish(tiered, TIERS_CA02E);
        JsonNode fixed = plan("FIXO", "PUBLIC");
        publish(fixed, PlatformPlanVersionIntegrationTest.FIXED_123_45);

        JsonNode plans = it.ok(get(SHOWCASE).param("companies", "37"), adminA).get("plans");
        JsonNode tieredCard = byCode(plans, "FAIXAS");
        JsonNode quote = tieredCard.get("quote");
        assertThat(quote.get("companiesCounted").asLong()).isEqualTo(37);
        assertThat(quote.get("tier").get("from").asInt()).isEqualTo(11);
        assertThat(quote.get("tier").get("to").asInt()).isEqualTo(50);
        assertThat(quote.get("monthlyAmount").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(quote.get("annualAmount").decimalValue()).isEqualByComparingTo("2700.00");
        assertThat(quote.get("memory")).extracting(JsonNode::asText).containsExactly(
                "Versão 1 do plano",
                "Preço pela faixa de empresas (o valor é o da faixa inteira, não por empresa)",
                "Empresas contadas: 37",
                "Faixa de 11 a 50 empresas: R$ 250,00 por mês",
                "Mensal: R$ 250,00",
                "Anual: R$ 250,00 × 12 = R$ 3.000,00, com desconto de 10% = R$ 2.700,00 (arredondado em 2 casas, metade para cima)");
        assertThat(tieredCard.get("tiers")).hasSize(3);

        // CT-03f: the fixed plan allows 10 companies - 37 passes the limit: no quote
        JsonNode fixedCard = byCode(plans, "FIXO");
        assertThat(fixedCard.get("fitsUsage").asBoolean()).isFalse();
        assertThat(fixedCard.get("quote").isNull()).isTrue();
        assertThat(fixedCard.get("tiers").isNull()).isTrue();
        assertThat(fixedCard.get("modules")).extracting(m -> m.get("label").asText())
                .containsExactly("Importação automática de XML", "Captura SIEG");

        // the real usage (2 companies): fits, 123,45 and 1.333,26
        JsonNode real = byCode(it.ok(get(SHOWCASE), adminA).get("plans"), "FIXO");
        assertThat(real.get("fitsUsage").asBoolean()).isTrue();
        assertThat(real.get("quote").get("monthlyAmount").decimalValue()).isEqualByComparingTo("123.45");
        assertThat(real.get("quote").get("annualAmount").decimalValue()).isEqualByComparingTo("1333.26");
        assertThat(real.get("quote").get("tier").isNull()).isTrue();

        MvcResult zero = it.call(get(SHOWCASE).param("companies", "0"), adminA);
        assertThat(status(zero)).isEqualTo(400);
        assertThat(it.code(zero)).isEqualTo("error.billing.companies.invalid");
        assertThat(status(it.call(get(SHOWCASE).param("companies", "100001"), adminA))).isEqualTo(400);
    }

    /** CA-02c and CT-03g: a private plan of firm A - only A sees it; the preview by firm follows. */
    @Test
    void privatePlansOnlyForTheirFirms() throws Exception {
        JsonNode privatePlan = plan("PROPOSTA-A", "PRIVATE");
        publish(privatePlan, null);
        it.ok(put(PLANS + "/" + privatePlan.get("id").asText() + "/firms").contentType(MediaType.APPLICATION_JSON)
                .content("{\"firmIds\":[\"" + firmA + "\"]}"), csadmin);
        JsonNode inactive = plan("FORA-DE-VENDA", "PUBLIC");
        publish(inactive, null);
        it.ok(put(PLANS + "/" + inactive.get("id").asText()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Fora\",\"visibility\":\"PUBLIC\",\"active\":false}"), csadmin);

        assertThat(it.ok(get(SHOWCASE), adminA).get("plans")).extracting(p -> p.get("code").asText()).containsExactly("PROPOSTA-A");
        assertThat(it.ok(get(SHOWCASE), adminB).get("plans")).isEmpty();
        assertThat(it.ok(get(PLANS + "/preview").param("firmId", firmA), csadmin).get("plans")).hasSize(1);
        assertThat(it.ok(get(PLANS + "/preview").param("firmId", firmA), csadmin).get("plans").get(0).get("visibility").asText())
                .isEqualTo("PRIVATE");
        assertThat(it.ok(get(PLANS + "/preview").param("firmId", firmB), csadmin).get("plans")).isEmpty();
        assertThat(it.ok(get(PLANS + "/preview"), csadmin).get("plans")).isEmpty();
        assertThat(it.code(it.call(get(PLANS + "/preview").param("firmId", java.util.UUID.randomUUID().toString()), csadmin)))
                .isEqualTo("error.platform.plan.firm.invalid");
        assertThat(status(it.call(get(PLANS + "/preview"), adminA))).isEqualTo(403);
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode plan(String code, String visibility) throws Exception {
        return it.ok(post(PLANS).contentType(MediaType.APPLICATION_JSON)
                .content(PlatformPlanIntegrationTest.planBody(code, "Plano " + code, visibility)), csadmin);
    }

    private void publish(JsonNode plan, String terms) throws Exception {
        String planId = plan.get("id").asText();
        String v1 = plan.get("versions").get(0).get("id").asText();
        if (terms != null) {
            it.ok(PlatformPlanVersionIntegrationTest.putVersion(planId, v1, terms), csadmin);
        }
        it.ok(PlatformPlanVersionIntegrationTest.publish(planId, v1, "Vitrine de teste"), csadmin);
    }

    private static JsonNode byCode(JsonNode plans, String code) {
        for (JsonNode plan : plans) {
            if (plan.get("code").asText().equals(code)) {
                return plan;
            }
        }
        throw new AssertionError("no plan " + code);
    }
}
