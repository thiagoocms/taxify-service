package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.service.pendency.PendencyFinder;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Fechamento do mês, F1 (spec 2026-11-30-fechamento-mes-etapas-4-a-6) end to end on the local MySQL, with the feature on and
 * the clock at 15/12/2026 in Recife: the catalog (draft, confirmation, versions, overlap, source), the holidays, the board
 * (CA-01 to CA-07, CT-19, CT-20), the Fronteira extract (CA-09, CT-09), the marking (CA-10, CA-11, CT-13 to CT-15), the firm
 * settings (CA-04), the access rules (CA-16 to CA-18) and the pendencies (CA-15). Fictitious firms, users and companies; the
 * obligations of the test have codes with the prefix {@code IT_} and are removed before and after each test.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.month-closing.enabled=true",
        "taxify.platform.admin-logins=it.mc.csadmin",
        "taxify.platform.firm-id=" + MonthClosingIntegrationTest.PLATFORM_FIRM,
        "taxify.reform.stock-survey.enabled=false"
})
class MonthClosingIntegrationTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000b1b01";
    private static final String CSADMIN = "it.mc.csadmin";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 15, 10, 0);
    private static final String BOARD = BASE + "/fiscal/month-closing";
    private static final String CATALOG = BASE + "/platform/obligation-types";
    private static final String HOLIDAYS = BASE + "/platform/holidays";
    private static final String SOURCE = "Fonte fictícia de teste, art. 1º";

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock monthClosingTestClock() {
            return new MutableClock(NOW);
        }
    }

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
    private PendencyFinder pendencyFinder;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private ReformItSupport it;
    private String csadmin;
    private String admin;
    private String fiscal;
    private String accounting;
    private String payroll;
    private String fiscalOtherFirm;
    private String blockedFiscal;
    private String firmA;
    private String simples;
    private String presumido;
    private String inactive;
    private String otherFirmCompany;
    private String blockedCompany;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itmc");
        it.assumeLocalDatabase();
        clock.set(NOW);
        cleanCatalog();
        it.removeFirm(PLATFORM_FIRM);
        it.rawFirm(PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(PLATFORM_FIRM, CSADMIN, "ADMIN", null);

        firmA = it.firm("Escritório Exemplo", "ACTIVE");
        it.user(firmA, "admin", "ADMIN", null);
        String fiscalId = it.user(firmA, "fiscal", "EMPLOYEE", "FISCAL");
        it.user(firmA, "contabil", "EMPLOYEE", "ACCOUNTING");
        it.user(firmA, "folha", "EMPLOYEE", "PAYROLL");
        simples = it.company(firmA, "Empresa Um Exemplo Ltda", ReformItSupport.cnpj("11222333", "0001"), "SIMPLES_NACIONAL");
        presumido = it.company(firmA, "Empresa Dois Exemplo Ltda", ReformItSupport.cnpj("22333444", "0001"), "LUCRO_PRESUMIDO");
        inactive = it.company(firmA, "Empresa Inativa Exemplo Ltda", ReformItSupport.cnpj("33444555", "0001"), "SIMPLES_NACIONAL");
        jdbc.update("UPDATE companies SET state_registration = '1234567/PE', address_city_code = '2611606' WHERE id = ?", simples);
        jdbc.update("UPDATE companies SET active = 0 WHERE id = ?", inactive);
        it.portfolio(fiscalId, simples);

        String firmB = it.firm("Escritório Outro", "ACTIVE");
        it.user(firmB, "fiscal.outro", "EMPLOYEE", "FISCAL");
        otherFirmCompany = it.company(firmB, "Empresa de Outro Exemplo Ltda", ReformItSupport.cnpj("44555666", "0001"), "SIMPLES_NACIONAL");

        String blocked = it.firm("Escritório Bloqueado", "BLOCKED");
        it.user(blocked, "fiscal.bloqueado", "EMPLOYEE", "FISCAL");
        blockedCompany = it.company(blocked, "Empresa Bloqueada Exemplo Ltda", ReformItSupport.cnpj("55666777", "0001"), "SIMPLES_NACIONAL");
        it.portfolio(it.user(blocked, "fiscal.bloqueado.2", "EMPLOYEE", "FISCAL"), blockedCompany);

        csadmin = it.token(CSADMIN);
        admin = it.token("admin");
        fiscal = it.token("fiscal");
        accounting = it.token("contabil");
        payroll = it.token("folha");
        fiscalOtherFirm = it.token("fiscal.outro");
        blockedFiscal = it.token("fiscal.bloqueado");
    }

    @AfterEach
    void tearDown() {
        it.removeAll();
        cleanCatalog();
        it.removeFirm(PLATFORM_FIRM);
    }

    /** The obligations and holidays of the tests only; the markings go with the companies (removeFirm). */
    private void cleanCatalog() {
        jdbc.update("DELETE o FROM company_obligations o JOIN obligation_types t ON t.id = o.obligation_type_id WHERE t.code LIKE 'IT\\_%'");
        jdbc.update("DELETE FROM company_obligation_settings WHERE obligation_code LIKE 'IT\\_%'");
        jdbc.update("DELETE FROM obligation_types WHERE code LIKE 'IT\\_%'");
        jdbc.update("DELETE FROM calendar_holidays WHERE name LIKE 'IT %'");
    }

    // ================================================================== catalog (FM-RN-01, CA-01, CA-19)

    @Test
    void ca01_aDraftIsInvisibleToTheFirms_confirmingMakesItAppear() throws Exception {
        String id = create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-01"));

        assertThat(codes(it.ok(get(BASE + "/obligation-types"), fiscal))).doesNotContain("IT_PGDAS_D");
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), fiscal))).isEmpty();
        assertThat(it.ok(get(CATALOG), csadmin).findValuesAsString("code")).contains("IT_PGDAS_D");

        confirm(id);

        assertThat(codes(it.ok(get(BASE + "/obligation-types"), fiscal))).contains("IT_PGDAS_D");
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), fiscal))).containsExactly("IT_PGDAS_D");
    }

    @Test
    void theSourceIsMandatory_theConfirmedEntryCannotBeConfirmedTwice_thePlatformOnlyWrites() throws Exception {
        ObjectNode noSource = def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01");
        noSource.put("sourceReference", "  ");
        MvcResult result = it.call(post(CATALOG).contentType(MediaType.APPLICATION_JSON).content(noSource.toString()), csadmin);
        assertThat(status(result)).isEqualTo(400);
        assertThat(it.code(result)).isEqualTo("error.obligation.type.source.required");

        String id = create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01"));
        confirm(id);
        MvcResult again = it.call(post(CATALOG + "/" + id + "/confirm"), csadmin);
        assertThat(status(again)).isEqualTo(409);
        assertThat(it.code(again)).isEqualTo("error.obligation.type.not.draft");

        // a firm ADMIN is not the platform admin
        assertThat(status(it.call(get(CATALOG), admin))).isEqualTo(403);
        assertThat(status(it.call(post(CATALOG).contentType(MediaType.APPLICATION_JSON).content(noSource.toString()), admin))).isEqualTo(403);
        assertThat(status(it.call(get(HOLIDAYS).param("year", "2026"), fiscal))).isEqualTo(403);
    }

    @Test
    void ca19_aNewConfirmedVersionEndsTheOldOneTheMonthBefore_andAMarkingKeepsItsDeadline() throws Exception {
        String v1 = create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-01"));
        confirm(v1);
        // marked while version 1 is the only one: the deadline of 21/12/2026 is kept in the row
        mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"DONE\",\"amount\":\"100.00\"}", fiscal);

        // editing the confirmed entry makes version 2 as a draft, from 2026-11, with the deadline on the 25th
        ObjectNode changed = def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 25, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-11");
        JsonNode v2 = it.ok(put(CATALOG + "/" + v1).contentType(MediaType.APPLICATION_JSON).content(changed.toString()), csadmin);
        assertThat(v2.get("version").asInt()).isEqualTo(2);
        assertThat(v2.get("status").asText()).isEqualTo("DRAFT");
        // while it is a draft the board still follows version 1
        assertThat(boardDueDate(simples, "2026-11")).isEqualTo("2026-12-21");

        confirm(v2.get("id").asText());

        // FM-RN-06: the marked line shows the deadline of its snapshot (21/12), not the one recalculated by version 2 (25/12)
        assertThat(boardDueDate(simples, "2026-11")).isEqualTo("2026-12-21");
        assertThat(boardDueDate(simples, "2026-10")).isEqualTo("2026-11-20");
        // FM-RN-06: the marking belongs to the obligation, not to a version: it is still DONE under version 2, no pendency comes back
        // and marking again updates the same row instead of making a second one
        assertThat(line("2026-11", simples, "IT_PGDAS_D").get("status").asText()).isEqualTo("DONE");
        assertThat(line("2026-11", simples, "IT_PGDAS_D").get("amount").asText()).isEqualTo("100.00");
        // the marking made under version 1 keeps its snapshot
        assertThat(jdbc.queryForObject("SELECT due_date FROM company_obligations WHERE company_id = ?", java.sql.Date.class, simples).toString())
                .isEqualTo("2026-12-21");
        assertThat(jdbc.queryForObject("SELECT obligation_version FROM company_obligations WHERE company_id = ?", Integer.class, simples))
                .isEqualTo(1);
        clock.set(LocalDateTime.of(2026, 12, 30, 9, 0));
        assertThat(types(pendencyFinder.find(companyRepository.findById(UUID.fromString(simples)).orElseThrow())))
                .doesNotContain("OBLIGATION_OVERDUE");
        clock.set(NOW);
        mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"DONE\",\"amount\":\"150.00\",\"version\":0}", fiscal);
        assertThat(count(simples)).isEqualTo(1);
        // marking again takes a new snapshot: version 2, deadline 25/12
        assertThat(boardDueDate(simples, "2026-11")).isEqualTo("2026-12-25");
        // undoing the marking brings back the deadline of the version in force
        mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"PENDING\",\"version\":1}", fiscal);
        assertThat(boardDueDate(simples, "2026-11")).isEqualTo("2026-12-25");
        mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"DONE\",\"amount\":\"150.00\"}", fiscal);
        assertThat(jdbc.queryForObject("SELECT obligation_version FROM company_obligations WHERE company_id = ?", Integer.class, simples))
                .as("the snapshot follows the last marking").isEqualTo(2);
        JsonNode versions = it.ok(get(CATALOG), csadmin);
        JsonNode old = versions.valueStream().filter(node -> node.get("version").asInt() == 1 && "IT_PGDAS_D".equals(node.get("code").asText()))
                .findFirst().orElseThrow();
        assertThat(old.get("validTo").asText()).isEqualTo("2026-10-01");
        assertThat(old.get("confirmedBy").asText()).isNotBlank();
    }

    @Test
    void aSecondConfirmedVersionOverlappingAnEarlierStartIsRefused() throws Exception {
        String v1 = create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-06"));
        confirm(v1);
        // a new version cannot start before the one it replaces
        ObjectNode earlier = def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 25, "NEXT", List.of(), null, "AUTO", "2026-03");
        assertThat(status(it.call(put(CATALOG + "/" + v1).contentType(MediaType.APPLICATION_JSON).content(earlier.toString()), csadmin))).isEqualTo(400);
        // two drafts of different versions that overlap: the second to be confirmed is refused
        JsonNode v2 = it.ok(put(CATALOG + "/" + v1).contentType(MediaType.APPLICATION_JSON)
                .content(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 25, "NEXT", List.of(), null, "AUTO", "2026-09").toString()), csadmin);
        confirm(v2.get("id").asText());
        // v3 from 2026-07 would sit inside v2 (from 2026-09 on), after v2 exists the newest is v2: editing v1 is refused
        MvcResult stale = it.call(put(CATALOG + "/" + v1).contentType(MediaType.APPLICATION_JSON)
                .content(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 26, "NEXT", List.of(), null, "AUTO", "2026-07").toString()), csadmin);
        assertThat(status(stale)).isEqualTo(409);
        assertThat(it.code(stale)).isEqualTo("error.obligation.type.newer.exists");
    }

    // ================================================================== holidays (FM-RN-05, CA-07, CT-10, CT-11)

    @Test
    void ca07_ct10_ct11_holidaysMoveTheDeadlineOnlyForWhoTheyApplyTo() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));
        JsonNode before = it.ok(get(BOARD).param("competence", "2026-11"), admin);
        assertThat(before.get("holidaysLoaded").asBoolean()).isFalse();
        assertThat(boardDueDate(simples, "2026-11")).isEqualTo("2026-12-21");

        // fictitious holiday of the city of Recife on 21/12/2026: the Simples company is in Recife (2611606), the other has no city
        ObjectNode city = json.createObjectNode().put("date", "2026-12-21").put("scope", "CITY").put("cityCode", "2611606").put("name", "IT Feriado municipal fictício");
        MvcResult created = it.call(post(HOLIDAYS).contentType(MediaType.APPLICATION_JSON).content(city.toString()), csadmin);
        assertThat(status(created)).isEqualTo(201);
        assertThat(status(it.call(post(HOLIDAYS).contentType(MediaType.APPLICATION_JSON).content(city.toString()), csadmin))).isEqualTo(409);

        assertThat(boardDueDate(simples, "2026-11")).isEqualTo("2026-12-22");
        assertThat(boardDueDate(presumido, "2026-11")).as("another city: the holiday does not apply").isEqualTo("2026-12-21");
        assertThat(it.ok(get(BOARD).param("competence", "2026-11"), admin).get("holidaysLoaded").asBoolean()).isTrue();
        assertThat(it.ok(get(BOARD + "/" + simples).param("competence", "2026-11"), admin).get("holidaysWarning").isNull()).isTrue();

        JsonNode list = it.ok(get(HOLIDAYS).param("year", "2026"), csadmin);
        assertThat(list.size()).isGreaterThanOrEqualTo(1);
        String id = created.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String holidayId = json.readTree(id).get("id").asText();
        assertThat(status(it.call(delete(HOLIDAYS + "/" + holidayId), csadmin))).isEqualTo(204);
        assertThat(boardDueDate(simples, "2026-11")).isEqualTo("2026-12-21");
    }

    @Test
    void theSheetWarnsWhenTheHolidaysOfTheYearAreNotRegistered() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));
        JsonNode sheet = it.ok(get(BOARD + "/" + simples).param("competence", "2026-11"), admin);
        assertThat(sheet.get("holidaysLoaded").asBoolean()).isFalse();
        assertThat(sheet.get("holidaysWarning").asText()).contains("2026").contains("Feriados");
    }

    // ================================================================== board (FM-RN-02 to FM-RN-07)

    @Test
    void ca02_ca03_ct19_ct20_theBoardAppliesTheFiltersOfTheRegistration() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-01")));
        confirm(create(def("IT_DESTDA_PE", "DeSTDA", "FIXED_DAY", 28, "NEXT", List.of("SIMPLES_NACIONAL"), "PE", "AUTO", "2026-01")));
        confirm(create(def("IT_DCTFWEB", "DCTFWeb", "LAST_BUSINESS_DAY", null, "NONE", List.of(), null, "OPT_IN", "2026-01")));

        JsonNode board = it.ok(get(BOARD).param("competence", "2026-11"), admin);
        // the inactive company never enters (CT-19); the Presumido one has no PGDAS-D/DeSTDA; the OPT_IN one stays out
        assertThat(board.get("totalElements").asInt()).isEqualTo(2);
        assertThat(boardCodes(board, simples)).containsExactly("IT_PGDAS_D", "IT_DESTDA_PE");
        assertThat(boardCodes(board, presumido)).isEmpty();
        assertThat(board.get("content").valueStream().map(row -> row.get("companyId").asText())).doesNotContain(inactive);
        JsonNode line = line(board, simples, "IT_PGDAS_D");
        assertThat(line.get("dueDate").asText()).isEqualTo("2026-12-21");
        assertThat(line.get("status").asText()).isEqualTo("PENDING");
        assertThat(line("2026-11", simples, "IT_DESTDA_PE").get("dueDate").asText()).isEqualTo("2026-12-28");
        JsonNode summary = board.get("summary");
        assertThat(summary.get("companies").asInt()).isEqualTo(2);
        assertThat(summary.get("pending").asInt()).isEqualTo(2);

        // CA-02: the same Simples company that became Presumido in 2026-12 loses the PGDAS-D from then on
        jdbc.update("INSERT INTO company_tax_regimes (id, company_id, tax_regime, valid_from, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'SIMPLES_NACIONAL', '2026-01-01', 0, 'it', ?)", UUID.randomUUID().toString(), simples, Timestamp.valueOf(NOW));
        jdbc.update("INSERT INTO company_tax_regimes (id, company_id, tax_regime, valid_from, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'LUCRO_PRESUMIDO', '2026-12-01', 0, 'it', ?)", UUID.randomUUID().toString(), simples, Timestamp.valueOf(NOW));
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), admin), simples)).contains("IT_PGDAS_D");
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-12"), admin), simples)).doesNotContain("IT_PGDAS_D");

        // CA-03: without the state registration in PE the DeSTDA is out
        jdbc.update("UPDATE companies SET state_registration = NULL WHERE id = ?", simples);
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), admin), simples)).containsExactly("IT_PGDAS_D");

        // CT-20: no regime in the competence: only the obligations with no regime filter, and the registration alert of the assessment
        jdbc.update("DELETE FROM company_tax_regimes WHERE company_id = ?", simples);
        jdbc.update("UPDATE companies SET tax_regime_type = NULL, tax_regime = NULL WHERE id = ?", simples);
        // another month than the ones read above: the assessment of those is cached and this test edits the registration behind the cache
        JsonNode noRegime = it.ok(get(BOARD).param("competence", "2026-09"), admin);
        assertThat(boardCodes(noRegime, simples)).isEmpty();
        assertThat(rowOf(noRegime, simples).get("alerts").valueStream().map(JsonNode::asText)).contains("REGIME_MISSING");
    }

    @Test
    void ca04_anAlwaysSettingMakesAnOptInObligationEnterFromItsCompetence() throws Exception {
        confirm(create(def("IT_DCTFWEB", "DCTFWeb", "LAST_BUSINESS_DAY", null, "NONE", List.of(), null, "OPT_IN", "2026-01")));
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), admin), simples)).isEmpty();

        // the firm's ADMIN writes; a FISCAL reads but does not write (FM-RN-16)
        String body = "{\"obligationCode\":\"IT_DCTFWEB\",\"mode\":\"ALWAYS\",\"fromCompetence\":\"2026-11\"}";
        assertThat(status(it.call(put(BASE + "/companies/" + simples + "/obligation-settings").contentType(MediaType.APPLICATION_JSON).content(body), fiscal)))
                .isEqualTo(403);
        JsonNode settings = it.ok(put(BASE + "/companies/" + simples + "/obligation-settings").contentType(MediaType.APPLICATION_JSON).content(body), admin);
        assertThat(settings.size()).isEqualTo(1);
        assertThat(it.ok(get(BASE + "/companies/" + simples + "/obligation-settings"), fiscal).get(0).get("mode").asText()).isEqualTo("ALWAYS");

        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-10"), admin), simples)).as("before it starts").isEmpty();
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), admin), simples)).containsExactly("IT_DCTFWEB");
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-12"), admin), simples)).containsExactly("IT_DCTFWEB");
        // 2026-11: the last business day of December 2026 is Thursday 31
        assertThat(boardDueDate(simples, "2026-11", "IT_DCTFWEB")).isEqualTo("2026-12-31");

        // NEVER over an AUTO obligation removes it; a null mode removes the setting
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-01")));
        it.ok(put(BASE + "/companies/" + simples + "/obligation-settings").contentType(MediaType.APPLICATION_JSON)
                .content("{\"obligationCode\":\"IT_PGDAS_D\",\"mode\":\"NEVER\",\"fromCompetence\":\"2026-11\"}"), admin);
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), admin), simples)).containsExactly("IT_DCTFWEB");
        it.ok(put(BASE + "/companies/" + simples + "/obligation-settings").contentType(MediaType.APPLICATION_JSON)
                .content("{\"obligationCode\":\"IT_PGDAS_D\",\"mode\":null,\"fromCompetence\":\"2026-11\"}"), admin);
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), admin), simples)).contains("IT_PGDAS_D");
        assertThat(status(it.call(put(BASE + "/companies/" + simples + "/obligation-settings").contentType(MediaType.APPLICATION_JSON)
                .content("{\"obligationCode\":\"IT_NOPE\",\"mode\":\"NEVER\"}"), admin))).isEqualTo(404);
    }

    /** FM-RN-03: a NEVER setting with a past start never takes out a line the user already marked. */
    @Test
    void aRetroactiveNeverSettingKeepsTheMarkedLine() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-01")));
        mark(simples, "IT_PGDAS_D", "2026-10", "{\"status\":\"DONE\"}", fiscal);
        String never = "{\"obligationCode\":\"IT_PGDAS_D\",\"mode\":\"NEVER\",\"fromCompetence\":\"2026-01\"}";
        it.ok(put(BASE + "/companies/" + simples + "/obligation-settings").contentType(MediaType.APPLICATION_JSON).content(never), admin);

        assertThat(line("2026-10", simples, "IT_PGDAS_D").get("status").asText()).as("marked: stays").isEqualTo("DONE");
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-09"), admin), simples)).as("unmarked: out").isEmpty();
        assertThat(boardCodes(it.ok(get(BOARD).param("competence", "2026-11"), admin), simples)).isEmpty();
    }

    /** A double click on the same new setting never ends in a 500: one wins, the other is a 409 or an update. */
    @Test
    void twoWritersOfTheSameSettingNeverGetA500() throws Exception {
        confirm(create(def("IT_DCTFWEB", "DCTFWeb", "LAST_BUSINESS_DAY", null, "NONE", List.of(), null, "OPT_IN", "2026-01")));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Callable<Integer> writer = () -> {
                barrier.await();
                return status(it.call(put(BASE + "/companies/" + simples + "/obligation-settings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"obligationCode\":\"IT_DCTFWEB\",\"mode\":\"ALWAYS\",\"fromCompetence\":\"2026-11\"}"), admin));
            };
            List<Future<Integer>> results = List.of(pool.submit(writer), pool.submit(writer));
            for (Future<Integer> result : results) {
                assertThat(result.get()).isIn(200, 409);
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM company_obligation_settings WHERE company_id = ?", Integer.class, simples))
                    .isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    /** The deadline rule is the Fiscal's choice: the offset and, for a fixed day, the non-business-day rule are mandatory. */
    @Test
    void theDeadlineRuleIsNeverFilledInByTheCode() throws Exception {
        ObjectNode noOffset = def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01");
        noOffset.remove("dueMonthOffset");
        MvcResult a = it.call(post(CATALOG).contentType(MediaType.APPLICATION_JSON).content(noOffset.toString()), csadmin);
        assertThat(status(a)).isEqualTo(400);
        assertThat(it.code(a)).isEqualTo("error.obligation.type.invalid");
        ObjectNode noRule = def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01");
        noRule.remove("nonBusinessDayRule");
        assertThat(status(it.call(post(CATALOG).contentType(MediaType.APPLICATION_JSON).content(noRule.toString()), csadmin))).isEqualTo(400);
        // for the other kinds of rule it does not apply and is stored as NONE
        ObjectNode lastDay = def("IT_DCTFWEB", "DCTFWeb", "LAST_BUSINESS_DAY", null, "NONE", List.of(), null, "AUTO", "2026-01");
        lastDay.remove("nonBusinessDayRule");
        assertThat(status(it.call(post(CATALOG).contentType(MediaType.APPLICATION_JSON).content(lastDay.toString()), csadmin))).isEqualTo(201);
    }

    @Test
    void filtersOrderAndPaging() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));
        // an overdue marking-less company comes first: the clock moves past the deadline of 21/12
        clock.set(LocalDateTime.of(2026, 12, 22, 9, 0));
        mark(presumido, "IT_PGDAS_D", "2026-11", "{\"status\":\"DONE\"}", admin);

        JsonNode board = it.ok(get(BOARD).param("competence", "2026-11"), admin);
        assertThat(board.get("content").get(0).get("companyId").asText()).as("the overdue one first").isEqualTo(simples);
        assertThat(board.get("summary").get("overdue").asInt()).isEqualTo(1);
        assertThat(board.get("summary").get("done").asInt()).isEqualTo(1);

        assertThat(it.ok(get(BOARD).param("competence", "2026-11").param("status", "DONE"), admin).get("totalElements").asInt()).isEqualTo(1);
        assertThat(it.ok(get(BOARD).param("competence", "2026-11").param("status", "OVERDUE,DONE"), admin).get("totalElements").asInt()).isEqualTo(2);
        assertThat(it.ok(get(BOARD).param("competence", "2026-11").param("regime", "LUCRO_PRESUMIDO"), admin).get("totalElements").asInt()).isEqualTo(1);
        assertThat(it.ok(get(BOARD).param("competence", "2026-11").param("search", "Dois"), admin).get("totalElements").asInt()).isEqualTo(1);
        assertThat(it.ok(get(BOARD).param("competence", "2026-11").param("obligationCode", "IT_OUTRA"), admin).get("totalElements").asInt()).isEqualTo(0);
        JsonNode second = it.ok(get(BOARD).param("competence", "2026-11").param("size", "1").param("page", "1"), admin);
        assertThat(second.get("content").size()).isEqualTo(1);
        assertThat(second.get("totalElements").asInt()).isEqualTo(2);
        assertThat(second.get("content").get(0).get("companyId").asText()).isEqualTo(presumido);
        // the page size is capped
        assertThat(it.ok(get(BOARD).param("competence", "2026-11").param("size", "5000"), admin).get("size").asInt()).isEqualTo(100);
        // the default competence is the previous month
        assertThat(it.ok(get(BOARD), admin).get("competence").asText()).isEqualTo("2026-11");
        assertThat(status(it.call(get(BOARD).param("competence", "11/2026"), admin))).isEqualTo(400);
    }

    @Test
    void aFiscalOnlySeesTheCompaniesOfTheirPortfolio() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));
        JsonNode board = it.ok(get(BOARD).param("competence", "2026-11"), fiscal);
        assertThat(board.get("totalElements").asInt()).isEqualTo(1);
        assertThat(board.get("content").get(0).get("companyId").asText()).isEqualTo(simples);
        // ACCOUNTING reads (VIEW) but cannot mark (CLOSE); PAYROLL has no access to the board
        assertThat(status(it.call(get(BOARD).param("competence", "2026-11"), accounting))).isEqualTo(200);
        assertThat(status(it.call(put(BOARD + "/" + simples + "/obligations/IT_PGDAS_D").param("competence", "2026-11")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"DONE\"}"), accounting))).isEqualTo(403);
        assertThat(status(it.call(get(BOARD).param("competence", "2026-11"), payroll))).isEqualTo(403);
    }

    /** CT-17: the number of queries of the board does not grow with the number of companies (no N+1). */
    @Test
    void ct17_theBoardRunsTheSameQueriesWhateverTheNumberOfCompanies() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-01")));
        confirm(create(def("IT_FRONTEIRA_PE", "Fronteira PE", "FROM_SOURCE", null, "NONE", List.of(), "PE", "AUTO", "2026-01")));
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        it.ok(get(BOARD).param("competence", "2026-11").param("size", "100"), admin); // warm up (assessment cache)
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            it.ok(get(BOARD).param("competence", "2026-11").param("size", "100"), admin);
            long few = statistics.getPrepareStatementCount();

            for (int i = 0; i < 40; i++) {
                String company = it.company(firmA, "Empresa em Lote " + i + " Ltda", ReformItSupport.cnpj(String.format("6%07d", i), "0001"), "SIMPLES_NACIONAL");
                jdbc.update("UPDATE companies SET state_registration = '7654321/PE' WHERE id = ?", company);
            }
            it.ok(get(BOARD).param("competence", "2026-11").param("size", "100"), admin); // warm up the new ones
            statistics.clear();
            JsonNode board = it.ok(get(BOARD).param("competence", "2026-11").param("size", "100"), admin);
            long many = statistics.getPrepareStatementCount();
            assertThat(board.get("totalElements").asInt()).isEqualTo(42);
            assertThat(many).as("queries with 42 companies = with 2").isEqualTo(few);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    // ================================================================== Fronteira (FM-RN-07, FM-RN-13, CA-09, CT-09)

    @Test
    void ca09_ct09_theFronteiraDeadlineAndTheSuggestionComeFromTheEfiscoExtract() throws Exception {
        confirm(create(def("IT_FRONTEIRA_PE", "Fronteira PE", "FROM_SOURCE", null, "NONE", List.of(), "PE", "AUTO", "2026-01")));

        // without an extract: no deadline
        assertThat(line("2026-11", simples, "IT_FRONTEIRA_PE").get("status").asText()).isEqualTo("NO_DEADLINE");
        assertThat(line("2026-11", simples, "IT_FRONTEIRA_PE").get("dueDate").isNull()).isTrue();
        JsonNode sheet = it.ok(get(BOARD + "/" + simples).param("competence", "2026-11"), admin);
        assertThat(sheet.get("blocks").get("fronteira").get("warnings").valueStream().map(JsonNode::asText))
                .anyMatch(text -> text.contains("Extrato do e-Fisco não encontrado"));

        insertExtract(simples, "2026-11", "500.00", "0.00", "2026-12-28");
        JsonNode open = line("2026-11", simples, "IT_FRONTEIRA_PE");
        assertThat(open.get("dueDate").asText()).isEqualTo("2026-12-28");
        assertThat(open.get("status").asText()).isEqualTo("PENDING");

        // paid at the source (CA-09): 500,00 due and 500,00 paid
        jdbc.update("UPDATE efisco_extracts SET icms_pago = 500.00 WHERE company_id = ?", simples);
        assertThat(line("2026-11", simples, "IT_FRONTEIRA_PE").get("status").asText()).isEqualTo("PAID_AT_SOURCE");
        JsonNode block = it.ok(get(BOARD + "/" + simples).param("competence", "2026-11"), admin).get("blocks").get("fronteira");
        assertThat(block.get("origin").asText()).isEqualTo("EFISCO_EXTRACT");
        assertThat(block.get("lines").get(0).get("amount").asText()).isEqualTo("500.00");
        assertThat(block.get("lines").get(0).get("dueDate").asText()).isEqualTo("2026-12-28");
        // the user can still mark it as done
        mark(simples, "IT_FRONTEIRA_PE", "2026-11", "{\"status\":\"DONE\"}", fiscal);
        assertThat(line("2026-11", simples, "IT_FRONTEIRA_PE").get("status").asText()).isEqualTo("DONE");
    }

    // ================================================================== marking (FM-RN-08, CA-10, CA-11, CT-13 to CT-15)

    @Test
    void ca10_theSecondWriterWithTheSameVersionGets409WithTheCurrentVersion() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));
        JsonNode first = mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"DONE\",\"amount\":\"1983.75\",\"doneAt\":\"2026-12-14\",\"notes\":\"guia paga\"}", fiscal);
        assertThat(first.get("status").asText()).isEqualTo("DONE");
        assertThat(first.get("amount").asText()).isEqualTo("1983.75");
        assertThat(first.get("version").asInt()).isEqualTo(0);
        assertThat(first.get("doneAt").asText()).isEqualTo("2026-12-14");
        assertThat(first.get("markedBy").asText()).contains("fiscal");
        assertThat(first.get("sourceReference").asText()).isEqualTo(SOURCE);
        assertThat(first.get("dueRuleText").asText()).isEqualTo("Dia 20 do mês seguinte; dia não útil: próximo dia útil");

        // both read version 0; the first to write wins
        JsonNode second = mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"DONE\",\"amount\":\"2000.00\",\"version\":0}", fiscal);
        assertThat(second.get("version").asInt()).isEqualTo(1);
        MvcResult stale = it.call(put(markUrl(simples, "IT_PGDAS_D", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"NOT_APPLICABLE\",\"version\":0}"), fiscal);
        assertThat(status(stale)).isEqualTo(409);
        JsonNode error = it.body(stale);
        assertThat(error.get("code").asText()).isEqualTo("error.obligation.conflict");
        assertThat(error.get("currentVersion").asInt()).isEqualTo(1);
        // without the version of an existing marking it is a conflict too
        assertThat(status(it.call(put(markUrl(simples, "IT_PGDAS_D", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DONE\"}"), fiscal))).isEqualTo(409);
    }

    @Test
    void ca11_ct13_ct14_theMarkingRules() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));

        MvcResult future = it.call(put(markUrl(simples, "IT_PGDAS_D", "2027-01")).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"DONE\"}"), fiscal);
        assertThat(status(future)).isEqualTo(400);
        assertThat(it.code(future)).isEqualTo("error.obligation.competence.future");

        MvcResult places = it.call(put(markUrl(simples, "IT_PGDAS_D", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DONE\",\"amount\":\"1983.755\"}"), fiscal);
        assertThat(status(places)).isEqualTo(400);
        assertThat(it.code(places)).isEqualTo("error.obligation.amount.invalid");
        assertThat(it.code(it.call(put(markUrl(simples, "IT_PGDAS_D", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"OVERDUE\"}"), fiscal))).isEqualTo("error.obligation.status.invalid");
        assertThat(it.code(it.call(put(markUrl(simples, "IT_PGDAS_D", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DONE\",\"doneAt\":\"2026-12-16\"}"), fiscal))).isEqualTo("error.obligation.done.date.invalid");
        assertThat(it.code(it.call(put(markUrl(simples, "IT_NOPE", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DONE\"}"), fiscal))).isEqualTo("error.obligation.type.not.found");
        // the Presumido company does not owe a catalog entry that is for the Simples only
        confirm(create(def("IT_DESTDA_PE", "DeSTDA", "FIXED_DAY", 28, "NEXT", List.of("SIMPLES_NACIONAL"), "PE", "AUTO", "2026-01")));
        MvcResult notApplicable = it.call(put(markUrl(presumido, "IT_DESTDA_PE", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DONE\"}"), admin);
        assertThat(status(notApplicable)).isEqualTo(404);
        assertThat(it.code(notApplicable)).isEqualTo("error.obligation.not.applicable");

        // DONE then PENDING removes the marking: the line goes back to being calculated (CT-14)
        mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"DONE\"}", fiscal);
        assertThat(count(simples)).isEqualTo(1);
        JsonNode back = mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"PENDING\",\"version\":0}", fiscal);
        assertThat(back.get("status").asText()).isEqualTo("PENDING");
        assertThat(back.get("version").isNull()).isTrue();
        assertThat(count(simples)).isZero();
        // NOT_APPLICABLE is stored too
        assertThat(mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"NOT_APPLICABLE\"}", fiscal).get("status").asText()).isEqualTo("NOT_APPLICABLE");
    }

    @Test
    void ct15_twoWritersOfTheFirstMarkingAtTheSameTime_oneWins_noDuplicateRow() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Callable<Integer> writer = () -> {
                barrier.await();
                return status(it.call(put(markUrl(simples, "IT_PGDAS_D", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DONE\",\"amount\":\"10.00\"}"), fiscal));
            };
            List<Future<Integer>> results = new ArrayList<>(List.of(pool.submit(writer), pool.submit(writer)));
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            assertThat(count(simples)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    // ================================================================== access (FM-RN-16, FM-RN-17, CA-16, CA-17, CA-18)

    @Test
    void ca16_ct18_aCompanyOfAnotherFirmOrOutsideThePortfolioIs404() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));
        assertThat(status(it.call(get(BOARD + "/" + otherFirmCompany).param("competence", "2026-11"), fiscal))).isEqualTo(404);
        assertThat(status(it.call(get(BOARD + "/" + otherFirmCompany).param("competence", "2026-11"), admin))).isEqualTo(404);
        assertThat(status(it.call(get(BOARD + "/" + presumido).param("competence", "2026-11"), fiscal))).as("outside the portfolio").isEqualTo(404);
        assertThat(status(it.call(put(markUrl(otherFirmCompany, "IT_PGDAS_D", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DONE\"}"), fiscal))).isEqualTo(404);
        assertThat(status(it.call(get(BASE + "/companies/" + otherFirmCompany + "/obligation-settings"), admin))).isEqualTo(404);
        // the other firm's own FISCAL has no portfolio at all: its company is not on its board either (no link)
        assertThat(it.ok(get(BOARD).param("competence", "2026-11"), fiscalOtherFirm).get("totalElements").asInt()).isZero();
    }

    @Test
    void ca17_aBlockedFirmReadsButCannotMark() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of(), null, "AUTO", "2026-01")));
        JsonNode board = it.ok(get(BOARD).param("competence", "2026-11"), it.token("fiscal.bloqueado.2"));
        assertThat(board.get("totalElements").asInt()).isEqualTo(1);
        assertThat(status(it.call(get(BOARD + "/" + blockedCompany).param("competence", "2026-11"), it.token("fiscal.bloqueado.2")))).isEqualTo(200);
        MvcResult write = it.call(put(markUrl(blockedCompany, "IT_PGDAS_D", "2026-11")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DONE\"}"), it.token("fiscal.bloqueado.2"));
        assertThat(status(write)).isEqualTo(403);
        assertThat(it.code(write)).isEqualTo("error.firm.access.blocked");
        assertThat(count(blockedCompany)).isZero();
        assertThat(blockedFiscal).isNotBlank();
    }

    // ================================================================== sheet (FM-RN-10 to FM-RN-14)

    @Test
    void theSheetBringsTheObligationsWithSourceAndTheBlocksOfItsRegime() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-01")));
        JsonNode sheet = it.ok(get(BOARD + "/" + simples).param("competence", "2026-11"), fiscal);
        assertThat(sheet.get("competence").asText()).isEqualTo("2026-11");
        assertThat(sheet.get("taxRegime").asText()).isEqualTo("SIMPLES_NACIONAL");
        assertThat(sheet.get("obligations").get(0).get("sourceReference").asText()).isEqualTo(SOURCE);
        JsonNode blocks = sheet.get("blocks");
        assertThat(blocks.get("simples").get("origin").asText()).isEqualTo("ASSESSMENT");
        assertThat(blocks.get("simples").get("warnings").get(0).asText()).startsWith("Prévia pelas notas. Não considera ST/monofásico");
        assertThat(blocks.get("presumido").isNull()).isTrue();
        assertThat(blocks.get("fronteira").isNull()).isFalse();
        // the Presumido company has the PIS/COFINS block and neither IRPJ nor CSLL (FM-RN-12, CA-14)
        JsonNode other = it.ok(get(BOARD + "/" + presumido).param("competence", "2026-11"), admin).get("blocks");
        assertThat(other.get("simples").isNull()).isTrue();
        assertThat(other.get("presumido").get("lines").valueStream().map(line -> line.get("description").asText()))
                .allSatisfy(description -> assertThat(description).containsAnyOf("PIS", "COFINS").doesNotContain("IRPJ").doesNotContain("CSLL"));
        assertThat(other.get("fronteira").isNull()).as("no state registration in PE").isTrue();
    }

    // ================================================================== pendencies (FM-RN-15, CA-15)

    @Test
    void ca15_anOverdueObligationBecomesAPendency_andGoesAwayWhenMarkedDone() throws Exception {
        confirm(create(def("IT_PGDAS_D", "PGDAS-D", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), null, "AUTO", "2026-01")));
        Company company = companyRepository.findById(UUID.fromString(simples)).orElseThrow();

        // 15/12: the deadline of 2026-11 is 21/12 (4 business days away: nothing yet), the one of 2026-12 is far
        assertThat(types(pendencyFinder.find(company))).doesNotContain("OBLIGATION_OVERDUE", "OBLIGATION_DUE_SOON");

        clock.set(LocalDateTime.of(2026, 12, 18, 9, 0));
        assertThat(types(pendencyFinder.find(company))).contains("OBLIGATION_DUE_SOON").doesNotContain("OBLIGATION_OVERDUE");

        clock.set(LocalDateTime.of(2026, 12, 22, 9, 0));
        List<PendencyFinder.Finding> overdue = pendencyFinder.find(company).stream()
                .filter(finding -> finding.type().name().equals("OBLIGATION_OVERDUE")).toList();
        assertThat(overdue).hasSize(1);
        assertThat(overdue.get(0).competence()).isEqualTo("2026-11");
        assertThat(overdue.get(0).detail()).doesNotContain("11222333").doesNotContain(simples);

        mark(simples, "IT_PGDAS_D", "2026-11", "{\"status\":\"DONE\"}", fiscal);
        assertThat(types(pendencyFinder.find(company))).doesNotContain("OBLIGATION_OVERDUE");
    }

    // ================================================================== helpers

    private ObjectNode def(String code, String name, String rule, Integer day, String nonBusiness, List<String> regimes, String ieUf,
                           String mode, String validFrom) {
        ObjectNode node = json.createObjectNode();
        node.put("code", code).put("name", name).put("kind", "DECLARATION").put("periodicity", "MONTHLY").put("dueRule", rule)
                .put("dueMonthOffset", 1).put("nonBusinessDayRule", nonBusiness).put("defaultMode", mode)
                .put("sourceReference", SOURCE).put("validFrom", validFrom + "-01");
        if (day != null) {
            node.put("dueDay", day);
        }
        if (ieUf != null) {
            node.put("requiresStateRegistrationUf", ieUf);
        }
        node.putArray("regimes").addAll(regimes.stream().map(json.getNodeFactory()::stringNode).toList());
        return node;
    }

    private String create(ObjectNode definition) throws Exception {
        MvcResult result = it.call(post(CATALOG).contentType(MediaType.APPLICATION_JSON).content(definition.toString()), csadmin);
        assertThat(status(result)).as(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(201);
        return it.body(result).get("id").asText();
    }

    private void confirm(String id) throws Exception {
        JsonNode confirmed = it.ok(post(CATALOG + "/" + id + "/confirm"), csadmin);
        assertThat(confirmed.get("status").asText()).isEqualTo("CONFIRMED");
    }

    private static String markUrl(String company, String code, String competence) {
        return BOARD + "/" + company + "/obligations/" + code + "?competence=" + competence;
    }

    private JsonNode mark(String company, String code, String competence, String body, String token) throws Exception {
        MockHttpServletRequestBuilder request = put(markUrl(company, code, competence)).contentType(MediaType.APPLICATION_JSON).content(body);
        return it.ok(request, token);
    }

    private List<String> codes(JsonNode list) {
        return list.valueStream().map(node -> node.get("code").asText()).toList();
    }

    private List<String> boardCodes(JsonNode board) {
        return board.get("content").valueStream().flatMap(row -> row.get("obligations").valueStream())
                .map(node -> node.get("code").asText()).toList();
    }

    private List<String> boardCodes(JsonNode board, String company) {
        JsonNode row = rowOf(board, company);
        return row == null ? List.of() : row.get("obligations").valueStream().map(node -> node.get("code").asText()).toList();
    }

    private JsonNode rowOf(JsonNode board, String company) {
        return board.get("content").valueStream().filter(row -> company.equals(row.get("companyId").asText())).findFirst().orElse(null);
    }

    private JsonNode line(JsonNode board, String company, String code) {
        return rowOf(board, company).get("obligations").valueStream().filter(node -> code.equals(node.get("code").asText())).findFirst().orElseThrow();
    }

    private JsonNode line(String competence, String company, String code) throws Exception {
        return line(it.ok(get(BOARD).param("competence", competence), admin), company, code);
    }

    private String boardDueDate(String company, String competence) throws Exception {
        return boardDueDate(company, competence, "IT_PGDAS_D");
    }

    private String boardDueDate(String company, String competence, String code) throws Exception {
        return line(competence, company, code).get("dueDate").asText();
    }

    private int count(String company) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM company_obligations WHERE company_id = ?", Integer.class, company);
    }

    private void insertExtract(String company, String period, String due, String paid, String dueDate) {
        Timestamp at = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, data_vencimento, icms_a_recolher, icms_pago,"
                + " imported_at, imported_by, deleted, created_by, created_date) VALUES (?, ?, ?, '0001', ?, ?, ?, ?, 'it', 0, 'it', ?)",
                UUID.randomUUID().toString(), company, period, dueDate, due, paid, at, at);
    }

    private static List<String> types(List<PendencyFinder.Finding> findings) {
        return findings.stream().map(finding -> finding.type().name()).toList();
    }
}
