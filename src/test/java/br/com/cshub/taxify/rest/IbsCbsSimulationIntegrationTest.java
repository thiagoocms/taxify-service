package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Calculadora de IBS/CBS (spec 2026-11-28) end to end on the local MySQL, with the flag on: the 2026 LAW row, the
 * fictitious 2027 (ESTIMATE, then LAW without restart) and 2029 (PENDING, only CBS) rows, no official cClassTrib table
 * (CLASS_TABLE_MISSING), the access rule (CA-RN-12), the blocked and trial firms (CT-CA-25), two firms with the same
 * answer (CT-CA-26), the number of queries (CT-CA-27), nothing written (CT-CA-29), the flag off (CA-CA-01) and the log
 * (CA-CA-10). Fictitious firms and users; the years 2027 and 2029 are removed before and after each test.
 */
@EnabledIfEnvironmentVariable(named = "DB_HOST", matches = "localhost|127\\.0\\.0\\.1",
        disabledReason = "integration test: only against a local MySQL (DB_HOST=localhost)")
@SpringBootTest(properties = {
        "taxify.reform.ibs-cbs-simulation.enabled=true",
        "taxify.capture-priority.purge-enabled=false",
        "taxify.saas.purge-enabled=false", "taxify.saas.trial-notice-enabled=false", "taxify.saas.access-enabled=false",
        "taxify.pendency-alerts.enabled=false", "taxify.password.reset-purge-enabled=false",
        "fiscal-xml.sync.enabled=false", "fiscal-xml.rectification.enabled=false", "fiscal-xml.purge.enabled=false",
        "sefaz.dist.enabled=false", "nfse.adn.enabled=false", "audit.enabled=false",
        "pendencies.enabled=false", "acessorias.sync-enabled=false", "billing.sync-enabled=false",
        "efisco.sync.enabled=false", "efisco.certidao.enabled=false", "taxify.reform.stock-survey.enabled=false"
})
@AutoConfigureMockMvc
class IbsCbsSimulationIntegrationTest {

    private static final String SIMULATIONS = BASE + "/reform/ibs-cbs-simulations";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 10, 0);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private IbsCbsSimulationProperties properties;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private ReformItSupport it;
    private String fiscal;
    private String accounting;
    private String payroll;
    private String blockedFiscal;
    private String trialFiscal;
    private String otherFirmFiscal;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itca");
        it.assumeLocalDatabase();
        properties.setEnabled(true);
        cleanYears();
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        it.user(firm, "fiscal", "EMPLOYEE", "FISCAL");
        it.user(firm, "contabil", "EMPLOYEE", "ACCOUNTING");
        it.user(firm, "folha", "EMPLOYEE", "PAYROLL");
        String blocked = it.firm("Escritório Bloqueado", "BLOCKED");
        it.user(blocked, "fiscal.bloqueado", "EMPLOYEE", "FISCAL");
        String trial = it.firm("Escritório Teste", "TRIAL");
        it.user(trial, "fiscal.teste", "EMPLOYEE", "FISCAL");
        String other = it.firm("Escritório Outro", "ACTIVE");
        it.user(other, "fiscal.outro", "EMPLOYEE", "FISCAL");
        fiscal = it.token("fiscal");
        accounting = it.token("contabil");
        payroll = it.token("folha");
        blockedFiscal = it.token("fiscal.bloqueado");
        trialFiscal = it.token("fiscal.teste");
        otherFirmFiscal = it.token("fiscal.outro");
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        properties.setEnabled(true);
        rootLogger.detachAppender(logs);
        cleanYears();
        it.removeAll();
    }

    /**
     * Removes the rate rows of 2027 and 2029 (and their history) from the test database: the fictitious years this test
     * inserts. Only ever runs on the local MySQL (assumeLocalDatabase); never point it at a database with real years.
     */
    private void cleanYears() {
        jdbc.update("DELETE FROM ibs_cbs_rate_changes WHERE rate_year IN (2027, 2029)");
        jdbc.update("DELETE FROM ibs_cbs_rates WHERE ano IN (2027, 2029)");
    }

    /** CA-CA-02 / CT-CA-01: 2026 LAW, only NCM, no table - the numbers, the JSON scales and the warnings. */
    @Test
    void onlyNcmIn2026() throws Exception {
        MvcResult raw = it.call(simulate(body(2026, "1000.00", null, "10063021", null)), fiscal);
        assertThat(status(raw)).as(raw.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        String text = raw.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(text).contains("\"amount\":1000.00")
                .contains("\"totals\":{\"cbsAmount\":9.00,\"ibsStateAmount\":1.00,\"ibsMunicipalAmount\":0.00,\"ibsAmount\":1.00,\"totalAmount\":10.00}")
                .contains("{\"tax\":\"CBS\",\"base\":1000.00,\"nominalRate\":0.9000,\"reduction\":0.0000,\"effectiveRate\":0.9000,\"amount\":9.00}");
        JsonNode body = it.body(raw);
        assertThat(body.get("outcome").asText()).isEqualTo("CALCULATED");
        assertThat(body.get("resultType").asText()).isEqualTo("OFFICIAL");
        assertThat(body.get("rate").get("status").asText()).isEqualTo("LAW");
        assertThat(body.get("classification").get("situation").asText()).isEqualTo("NOT_INFORMED");
        assertThat(body.get("classification").get("cst").asText()).isEqualTo("000");
        assertThat(body.get("ncmInfo").get("situation").asText()).isEqualTo("NOT_CHECKED");
        assertThat(codes(body.get("warnings"))).containsExactly("NO_CLASS_CODE", "TEST_YEAR", "SIMULATION_ONLY");
        assertThat(body.get("calculationSteps").get(0).get("value").asText()).isEqualTo("R$ 1.000,00");
        assertThat(body.get("calculatedAt").asText()).endsWith("-03:00");

        JsonNode features = it.ok(get(BASE + "/reform/features"), fiscal);
        assertThat(features.get("ibsCbsSimulation").get("enabled").asBoolean()).isTrue();
    }

    /** CA-CA-03 / CT-CA-21: no official cClassTrib table in the Taxify yet. */
    @Test
    void classCodeWithoutTheOfficialTable() throws Exception {
        JsonNode body = it.ok(simulate(body(2026, "1000.00", "200010", null, "2026-03-10")), accounting);
        assertThat(body.get("outcome").asText()).isEqualTo("NOT_CALCULATED");
        assertThat(codes(body.get("reasons"))).containsExactly("CLASS_TABLE_MISSING");
        assertThat(body.get("taxes")).isEmpty();
        assertThat(body.get("totals").isNull()).isTrue();
        assertThat(body.get("resultType").isNull()).isTrue();
        assertThat(body.get("classification").get("situation").asText()).isEqualTo("NO_TABLE");
        assertThat(body.get("classification").get("tableSituation").asText()).isEqualTo("NO_TABLE");
    }

    /** CA-CA-05, CT-CA-20 and CT-CA-24: ESTIMATE is REFERENCE; turned into LAW it is OFFICIAL at the next call. */
    @Test
    void referenceThenOfficialWithoutRestart() throws Exception {
        insertYear(2027, "ESTIMATE", "8.8000", "0.1000", "0.0000");
        JsonNode estimate = it.ok(simulate(body(2027, "1000.00", null, "10063021", null)), fiscal);
        assertThat(estimate.get("resultType").asText()).isEqualTo("REFERENCE");
        assertThat(codes(estimate.get("warnings"))).containsExactly("RATE_NOT_LAW", "NO_CLASS_CODE", "SIMULATION_ONLY");
        assertThat(estimate.get("totals").get("totalAmount").decimalValue()).isEqualByComparingTo("89.00");

        jdbc.update("UPDATE ibs_cbs_rates SET status = 'LAW', legal_basis = 'Ato fictício de teste',"
                + " source_url = 'https://exemplo.test/ato' WHERE ano = 2027");
        JsonNode law = it.ok(simulate(body(2027, "1000.00", null, "10063021", null)), fiscal);
        assertThat(law.get("resultType").asText()).isEqualTo("OFFICIAL");

        insertYear(2029, "PENDING", "8.0000", null, null);
        JsonNode pending = it.ok(simulate(body(2029, "1000.00", null, "10063021", null)), fiscal);
        assertThat(codes(pending.get("reasons"))).containsExactly("RATE_INCOMPLETE");
        assertThat(pending.get("rate").get("ibsStateRate").isNull()).isTrue();

        JsonNode noRow = it.ok(simulate(body(2030, "1000.00", null, "10063021", null)), fiscal);
        assertThat(codes(noRow.get("reasons"))).containsExactly("NO_RATE_FOR_YEAR");
        assertThat(noRow.get("rate").isNull()).isTrue();
    }

    /** CA-CA-09: without INVOICES_VIEW nor TAX_ASSESSMENT_VIEW, 403. */
    @Test
    void onlyCompaniesViewIsForbidden() throws Exception {
        MvcResult result = it.call(simulate(body(2026, "1000.00", null, "10063021", null)), payroll);
        assertThat(status(result)).isEqualTo(403);
        assertThat(it.code(result)).isEqualTo("error.access.denied");
    }

    /** CA-CA-08, CT-CA-25 and CT-CA-29: blocked, trial and active firms all get 200, and no table gains a row. */
    @Test
    void blockedTrialAndActiveFirmsAndNothingIsWritten() throws Exception {
        Map<String, Long> before = rowCounts();
        for (String token : List.of(blockedFiscal, trialFiscal, fiscal)) {
            JsonNode body = it.ok(simulate(body(2026, "1000.00", null, "10063021", null)), token);
            assertThat(body.get("totals").get("totalAmount").decimalValue()).isEqualByComparingTo("10.00");
        }
        assertThat(rowCounts()).isEqualTo(before);

        // the blocked firm is really read-only: a write is refused before the controller
        MvcResult write = it.call(post(BASE + "/fronteira/regras").contentType(MediaType.APPLICATION_JSON).content("{}"),
                blockedFiscal);
        assertThat(status(write)).isEqualTo(403);
        assertThat(it.code(write)).isEqualTo("error.firm.access.blocked");
    }

    /** CT-CA-26: two firms, same input, same answer (no firm data in the calculation). */
    @Test
    void twoFirmsGetTheSameAnswer() throws Exception {
        String input = body(2026, "1234.56", null, "10063021", null);
        ObjectNode first = (ObjectNode) it.ok(simulate(input), fiscal);
        ObjectNode second = (ObjectNode) it.ok(simulate(input), otherFirmFiscal);
        first.remove("calculatedAt");
        second.remove("calculatedAt");
        assertThat(second).isEqualTo(first);
        assertThat(first.get("totals").get("totalAmount").decimalValue()).isEqualByComparingTo("12.34");
    }

    /** CA-RN-02 over HTTP: the error codes, invalidField at the top, and 10.005 refused (never rounded by Jackson). */
    @Test
    void entryErrors() throws Exception {
        expectInvalid("{\"year\":2026,\"amount\":10.005,\"ncm\":\"10063021\"}", "error.reform.simulation.amount.invalid", "amount");
        expectInvalid(body(2025, "1000.00", null, "10063021", null), "error.reform.simulation.year.invalid", "year");
        expectInvalid(body(2026, "1000.00", "20001", null, null), "error.reform.simulation.class.code.invalid", "classCode");
        expectInvalid(body(2026, "1000.00", null, "1006.30.21", null), "error.reform.simulation.ncm.invalid", "ncm");
        expectInvalid(body(2026, "1000.00", null, "10063021", "2027-01-01"), "error.reform.simulation.date.invalid", "operationDate");
        MvcResult missing = it.call(simulate(body(2026, "1000.00", null, null, null)), fiscal);
        assertThat(status(missing)).isEqualTo(400);
        assertThat(it.code(missing)).isEqualTo("error.reform.simulation.code.required");
        assertThat(it.body(missing).get("message").asText()).isEqualTo("Informe o cClassTrib ou o NCM.");
        assertThat(messages()).anyMatch(m -> m.startsWith("reform.simulation.invalid code=error.reform.simulation.amount.invalid userId="));
    }

    /** CA-CA-01: the flag off answers 404 and the menu hides the item. */
    @Test
    void flagOff() throws Exception {
        properties.setEnabled(false);
        MvcResult result = it.call(simulate(body(2026, "1000.00", null, "10063021", null)), fiscal);
        assertThat(status(result)).isEqualTo(404);
        assertThat(it.code(result)).isEqualTo("error.reform.simulation.disabled");
        JsonNode features = it.ok(get(BASE + "/reform/features"), fiscal);
        assertThat(features.get("ibsCbsSimulation").get("enabled").asBoolean()).isFalse();
    }

    /**
     * CT-CA-27: with cClassTrib and NCM, the simulation itself runs at most 3 queries (CA-RN-11). The baseline is the same
     * POST with the flag off - same filters, interceptor and security, no calculator query (it stops at the 404).
     */
    @Test
    void queriesPerCall() throws Exception {
        String input = body(2026, "1000.00", "200010", "10063021", "2026-03-10");
        it.ok(simulate(input), fiscal); // warm up
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            properties.setEnabled(false);
            statistics.clear();
            assertThat(status(it.call(simulate(input), fiscal))).isEqualTo(404);
            long baseline = statistics.getPrepareStatementCount();
            properties.setEnabled(true);
            statistics.clear();
            it.ok(simulate(input), fiscal);
            long withSimulation = statistics.getPrepareStatementCount();
            long rateQueries = Arrays.stream(statistics.getQueries()).filter(q -> q.contains("IbsCbsRate")).count();
            assertThat(withSimulation - baseline).as("queries of the calculator").isBetween(1L, 3L);
            assertThat(rateQueries).as("the year's rate row, once").isEqualTo(1);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    /** CA-CA-10: the log has the codes, never the amount, the NCM nor the memória text. */
    @Test
    void logWithoutAmountNorNcm() throws Exception {
        it.ok(simulate(body(2026, "4567.89", null, "10063021", null)), fiscal);
        assertThat(messages()).anyMatch(m -> m.startsWith("reform.simulation.done year=2026 outcome=CALCULATED reason=null"
                + " resultType=OFFICIAL cst=000 hasClassCode=false hasNcm=true userId="));
        String all = String.join("\n", messages());
        assertThat(all).doesNotContain("4567").doesNotContain("4.567").doesNotContain("10063021").doesNotContain("R$ ");
    }

    // ------------------------------------------------------------------ helpers

    private MockHttpServletRequestBuilder simulate(String body) {
        return post(SIMULATIONS).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private void expectInvalid(String body, String code, String field) throws Exception {
        MvcResult result = it.call(simulate(body), fiscal);
        assertThat(status(result)).as(code).isEqualTo(400);
        assertThat(it.code(result)).isEqualTo(code);
        assertThat(it.body(result).get("invalidField").asText()).isEqualTo(field);
    }

    private static String body(int year, String amount, String classCode, String ncm, String date) {
        return "{\"year\":" + year + ",\"amount\":" + amount + ",\"classCode\":" + quoted(classCode) + ",\"ncm\":" + quoted(ncm)
                + ",\"operationDate\":" + quoted(date) + "}";
    }

    private static String quoted(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private void insertYear(int year, String status, String cbs, String state, String municipal) {
        jdbc.update("INSERT INTO ibs_cbs_rates (ano, aliquota_cbs, aliquota_ibs_uf, aliquota_ibs_mun, status, version, deleted,"
                + " created_by, created_date) VALUES (?, ?, ?, ?, ?, 0, 0, 'it', NOW(6))", year, cbs, state, municipal, status);
    }

    private static List<String> codes(JsonNode list) {
        return StreamSupport.stream(list.spliterator(), false).map(n -> n.get("code").asText()).toList();
    }

    private Map<String, Long> rowCounts() {
        List<String> tables = jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()"
                + " AND table_type = 'BASE TABLE' ORDER BY table_name", String.class);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : tables) {
            counts.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM `" + table + "`", Long.class));
        }
        return counts;
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
