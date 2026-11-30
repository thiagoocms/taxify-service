package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA da F1 do fechamento do mes por HTTP real (servidor em porta aleatoria, java.net.http), com a chave ligada e o relogio
 * em 15/12/2026 (Recife). Dados ficticios (@exemplo.test, CNPJ ficticio valido), apagados no fim. So roda em MySQL local.
 * Um AfterEach le os eventos do logback e falha se aparecer CNPJ, login, e-mail ou token.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.month-closing.enabled=true",
        "taxify.platform.admin-logins=qa.fm.csadmin", "taxify.platform.owner-logins=qa.fm.csadmin",
        "taxify.platform.firm-id=" + MonthClosingQaHttpTest.PLATFORM_FIRM,
        "taxify.reform.stock-survey.enabled=false"
})
class MonthClosingQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000fa001";
    private static final String CSADMIN = "qa.fm.csadmin";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final String KEY = "taxify.fiscal.month-closing-board";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 15, 10, 0);
    private static final Random RANDOM = new Random();
    private static final String SRC = "Fonte ficticia de QA, art. 1";

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaMonthClosingClock() {
            return new MutableClock(NOW);
        }
    }

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MutableClock clock;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<String> firms = new CopyOnWriteArrayList<>();
    private final String prefix = "qafm" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final List<String> sensitive = new ArrayList<>();

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }

        String code() {
            JsonNode b = body();
            return b.has("code") ? b.get("code").asText() : null;
        }
    }

    private String firmA;
    private String firmB;
    private String simples;
    private String presumido;
    private String otherCompany;
    private String csadmin;
    private String admin;
    private String fiscal;
    private String adminB;
    private String payroll;

    @BeforeEach
    void setUp() throws Exception {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        clock.set(NOW);
        logs.list.clear();
        logs.start();
        root.addAppender(logs);
        cleanCatalog();
        removeFirm(PLATFORM_FIRM);
        rawFirm(PLATFORM_FIRM, "CS Hub (teste QA)", null);
        user(PLATFORM_FIRM, CSADMIN, "ADMIN", null);

        firmA = firm("Escritorio Alfa", "ACTIVE");
        firmB = firm("Escritorio Beta", "ACTIVE");
        user(firmA, "admin", "ADMIN", null);
        String fiscalId = user(firmA, "fiscal", "EMPLOYEE", "FISCAL");
        user(firmA, "folha", "EMPLOYEE", "PAYROLL");
        user(firmB, "admin.beta", "ADMIN", null);
        simples = company(firmA, "Empresa Um Exemplo Ltda", cnpj("11222333", "0001"), "SIMPLES_NACIONAL");
        presumido = company(firmA, "Empresa Dois Exemplo Ltda", cnpj("22333444", "0001"), "LUCRO_PRESUMIDO");
        otherCompany = company(firmB, "Empresa Beta Exemplo Ltda", cnpj("44555666", "0001"), "SIMPLES_NACIONAL");
        jdbc.update("UPDATE companies SET state_registration = '1234567/PE', address_city_code = '2611606', opening_date = '2019-05-01' WHERE id = ?", simples);
        jdbc.update("UPDATE companies SET opening_date = '2019-05-01' WHERE id IN (?, ?)", presumido, otherCompany);
        portfolio(fiscalId, simples);
        sensitive.addAll(List.of("11222333000", "22333444000", "44555666000", prefix + "admin", prefix + "fiscal", "@exemplo.test", PASSWORD));

        csadmin = token(CSADMIN);
        admin = token("admin");
        fiscal = token("fiscal");
        payroll = token("folha");
        adminB = token("admin.beta");
        // controle de funcionalidades por escritorio desligado no ambiente (modulo off): vale so o teto da chave
    }

    @AfterEach
    void tearDown() {
        root.detachAppender(logs);
        try {
            List<String> leaks = new ArrayList<>();
            for (ILoggingEvent event : new ArrayList<>(logs.list)) {
                String line = event.getFormattedMessage();
                for (String s : sensitive) {
                    if (line.contains(s)) {
                        leaks.add(s + " -> " + line);
                    }
                }
                if (line.matches(".*\\b\\d{14}\\b.*")) {
                    leaks.add("CNPJ-like -> " + line);
                }
            }
            assertThat(leaks).as("sensitive data in the logs").isEmpty();
        } finally {
            cleanCatalog();
            for (String f : firms) {
                removeFirm(f);
            }
            firms.clear();
            removeFirm(PLATFORM_FIRM);
            jdbc.update("UPDATE feature_flags SET stage = 'DEVELOPMENT' WHERE flag_key = ?", KEY);
            jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1 WHERE id = 1");
        }
    }

    /** The platform owner releases the feature to everybody, like the console would (stage GENERAL). */
    private void releaseFeature() throws Exception {
        Resp detail = call("GET", "/platform/features/" + KEY, csadmin, null);
        assertThat(detail.status()).as(detail.raw()).isEqualTo(200);
        long version = detail.body().get("version").asLong();
        ObjectNode body = json.createObjectNode().put("stage", "GENERAL").put("reason", "QA libera para testar a F1 do fechamento").put("version", version);
        Resp r = call("PUT", "/platform/features/" + KEY + "/stage", csadmin, body);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
    }

    // ================================================================== catalog + deadlines by hand

    @Test
    void catalogFlowAndDeadlinesConferredByHand() throws Exception {
        // draft: invisible to the firm (CA-01)
        String id = create(def("QA_PGDAS", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), "AUTO", "2026-01-01"));
        assertThat(codes(call("GET", "/obligation-types", fiscal, null).body())).doesNotContain("QA_PGDAS");
        assertThat(boardCodes(board(fiscal, "2026-11"))).doesNotContain("QA_PGDAS");
        assertThat(call("GET", "/fiscal/month-closing/" + simples + "?competence=2026-11", fiscal, null).body().get("obligations")).isEmpty();
        confirm(id);
        assertThat(codes(call("GET", "/obligation-types", fiscal, null).body())).contains("QA_PGDAS");

        // CT-01: 20/12/2026 is a Sunday -> Monday 21/12; holidays of 2026 not loaded
        JsonNode b = board(fiscal, "2026-11");
        assertThat(line(b, simples, "QA_PGDAS").get("dueDate").asText()).isEqualTo("2026-12-21");
        assertThat(line(b, simples, "QA_PGDAS").get("status").asText()).isEqualTo("PENDING");
        assertThat(b.get("holidaysLoaded").asBoolean()).isFalse();
        JsonNode sheet = sheet(fiscal, simples, "2026-11");
        assertThat(sheet.get("holidaysLoaded").asBoolean()).isFalse();
        assertThat(sheet.get("holidaysWarning").asText()).contains("2026");
        assertThat(sheet.at("/obligations/0/sourceReference").asText()).isEqualTo(SRC);

        // CA-07 / CT-11: national holiday on 21/12 -> 22/12 and holidaysLoaded
        Resp h = call("POST", "/platform/holidays", csadmin, json.readTree("{\"date\":\"2026-12-21\",\"scope\":\"NATIONAL\",\"name\":\"QA feriado ficticio\",\"sourceReference\":\"teste\"}"));
        assertThat(h.status()).as(h.raw()).isEqualTo(201);
        String holidayId = h.body().get("id").asText();
        b = board(fiscal, "2026-11");
        assertThat(line(b, simples, "QA_PGDAS").get("dueDate").asText()).isEqualTo("2026-12-22");
        assertThat(b.get("holidaysLoaded").asBoolean()).isTrue();
        assertThat(sheet(fiscal, simples, "2026-11").get("holidaysLoaded").asBoolean()).isTrue();
        assertThat(call("POST", "/platform/holidays", csadmin, json.readTree("{\"date\":\"2026-12-21\",\"scope\":\"NATIONAL\",\"name\":\"QA de novo\"}")).status()).isEqualTo(409);
        assertThat(call("POST", "/platform/holidays", csadmin, json.readTree("{\"date\":\"2026-12-22\",\"scope\":\"CITY\",\"uf\":\"PE\",\"cityCode\":\"2611606\",\"name\":\"QA\"}")).status()).isEqualTo(400);
        assertThat(call("POST", "/platform/holidays", admin, json.readTree("{\"date\":\"2026-12-23\",\"scope\":\"NATIONAL\",\"name\":\"QA\"}")).status()).isEqualTo(403);
        // CITY holiday of another city does not apply (CT-10)
        Resp city = call("POST", "/platform/holidays", csadmin, json.readTree("{\"date\":\"2026-12-22\",\"scope\":\"CITY\",\"cityCode\":\"3550308\",\"name\":\"QA outra cidade\"}"));
        assertThat(city.status()).as(city.raw()).isEqualTo(201);
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_PGDAS").get("dueDate").asText()).isEqualTo("2026-12-22");
        assertThat(call("DELETE", "/platform/holidays/" + city.body().get("id").asText(), csadmin, null).status()).isEqualTo(204);
        assertThat(call("GET", "/platform/holidays?year=2026", csadmin, null).body().toString()).contains("QA feriado ficticio");
        assertThat(call("DELETE", "/platform/holidays/" + holidayId, csadmin, null).status()).isEqualTo(204);
        b = board(fiscal, "2026-11");
        assertThat(line(b, simples, "QA_PGDAS").get("dueDate").asText()).isEqualTo("2026-12-21");
        assertThat(b.get("holidaysLoaded").asBoolean()).isFalse();

        // CT-02 PREVIOUS, CT-03 day 28, CT-04, CT-05 (month turn), CT-06 last business day (year turn), CT-07/08 quarterly
        confirm(create(def("QA_PREV", "FIXED_DAY", 20, "PREVIOUS", List.of(), "AUTO", "2026-01-01")));
        confirm(create(def("QA_D28", "FIXED_DAY", 28, "NEXT", List.of(), "AUTO", "2026-01-01")));
        confirm(create(def("QA_D31", "FIXED_DAY", 31, "NEXT", List.of(), "AUTO", "2026-01-01")));
        confirm(create(def("QA_LBD", "LAST_BUSINESS_DAY", null, "NONE", List.of(), "AUTO", "2026-01-01")));
        ObjectNode quarterly = def("QA_TRI", "LAST_BUSINESS_DAY", null, "NONE", List.of(), "AUTO", "2026-01-01");
        quarterly.put("periodicity", "QUARTERLY");
        confirm(create(quarterly));
        b = board(fiscal, "2026-11");
        assertThat(line(b, simples, "QA_PREV").get("dueDate").asText()).isEqualTo("2026-12-18");
        assertThat(line(b, simples, "QA_D28").get("dueDate").asText()).isEqualTo("2026-12-28");
        assertThat(boardCodes(b)).doesNotContain("QA_TRI");
        b = board(fiscal, "2026-12");
        assertThat(line(b, simples, "QA_LBD").get("dueDate").asText()).isEqualTo("2027-01-29");
        assertThat(line(b, simples, "QA_TRI").get("dueDate").asText()).isEqualTo("2027-01-29");
        assertThat(b.get("holidaysLoaded").asBoolean()).as("2027 has no holidays").isFalse();
        b = board(fiscal, "2027-01");
        assertThat(line(b, simples, "QA_D28").get("dueDate").asText()).isEqualTo("2027-03-01");
        assertThat(line(b, simples, "QA_D31").get("dueDate").asText()).isEqualTo("2027-03-01");
        // the deadline rule is data: a rule without dueDay is refused
        ObjectNode bad = def("QA_BAD", "FIXED_DAY", null, "NEXT", List.of(), "AUTO", "2026-01-01");
        Resp r = call("POST", "/platform/obligation-types", csadmin, bad);
        assertThat(r.status()).as(r.raw()).isEqualTo(400);
        // no source: refused
        ObjectNode noSource = def("QA_NOSRC", "FIXED_DAY", 10, "NEXT", List.of(), "AUTO", "2026-01-01");
        noSource.remove("sourceReference");
        assertThat(call("POST", "/platform/obligation-types", csadmin, noSource).status()).isEqualTo(400);
        // confirming twice -> 409
        assertThat(call("POST", "/platform/obligation-types/" + id + "/confirm", csadmin, null).status()).isEqualTo(409);
    }

    // ================================================================== marking, versions, settings

    @Test
    void markingConflictsVersionsAndSettings() throws Exception {
        String id = create(def("QA_PGDAS", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), "AUTO", "2026-01-01"));
        confirm(id);
        String url = "/fiscal/month-closing/" + simples + "/obligations/QA_PGDAS?competence=2026-11";

        Resp first = call("PUT", url, fiscal, json.readTree("{\"status\":\"DONE\",\"amount\":\"1983.75\",\"doneAt\":\"2026-12-14\",\"notes\":\"guia paga\"}"));
        assertThat(first.status()).as(first.raw()).isEqualTo(200);
        long v1 = first.body().get("version").asLong();
        assertThat(first.body().get("amount").asText()).isEqualTo("1983.75");
        assertThat(first.body().get("status").asText()).isEqualTo("DONE");
        // two users with the same version: one 200, the other 409 with currentVersion
        Resp ok = call("PUT", url, fiscal, json.readTree("{\"status\":\"DONE\",\"amount\":\"2000.00\",\"version\":" + v1 + "}"));
        assertThat(ok.status()).as(ok.raw()).isEqualTo(200);
        Resp stale = call("PUT", url, admin, json.readTree("{\"status\":\"NOT_APPLICABLE\",\"version\":" + v1 + "}"));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.code()).isEqualTo("error.obligation.conflict");
        assertThat(stale.body().get("currentVersion").asLong()).isEqualTo(ok.body().get("version").asLong());
        long cur = ok.body().get("version").asLong();
        // validations
        assertThat(call("PUT", url, fiscal, json.readTree("{\"status\":\"DONE\",\"amount\":\"1983.755\",\"version\":" + cur + "}")).code()).isEqualTo("error.obligation.amount.invalid");
        assertThat(call("PUT", "/fiscal/month-closing/" + simples + "/obligations/QA_PGDAS?competence=2027-01", fiscal, json.readTree("{\"status\":\"DONE\"}")).code()).isEqualTo("error.obligation.competence.future");
        assertThat(call("PUT", url, fiscal, json.readTree("{\"status\":\"DONE\",\"amount\":\"-1\",\"version\":" + cur + "}")).status()).isEqualTo(400);
        assertThat(call("PUT", url, fiscal, json.readTree("{\"status\":\"DONE\",\"doneAt\":\"2026-12-16\",\"version\":" + cur + "}")).code()).isEqualTo("error.obligation.done.date.invalid");
        assertThat(call("PUT", url, fiscal, json.readTree("{\"status\":\"BOGUS\"}")).status()).isEqualTo(400);
        assertThat(call("PUT", "/fiscal/month-closing/" + simples + "/obligations/QA_PGDAS?competence=2026-13", fiscal, json.readTree("{\"status\":\"DONE\"}")).status()).isEqualTo(400);
        assertThat(call("PUT", "/fiscal/month-closing/" + simples + "/obligations/NAO_EXISTE?competence=2026-11", fiscal, json.readTree("{\"status\":\"DONE\"}")).status()).isEqualTo(404);
        // an obligation that does not apply to a Presumido company: 404 not applicable
        assertThat(call("PUT", "/fiscal/month-closing/" + presumido + "/obligations/QA_PGDAS?competence=2026-11", admin, json.readTree("{\"status\":\"DONE\"}")).code()).isEqualTo("error.obligation.not.applicable");

        // CA-19 + survives a new version with validFrom in the same competence: marking and snapshot stay
        ObjectNode v2 = def("QA_PGDAS", "FIXED_DAY", 25, "NEXT", List.of("SIMPLES_NACIONAL"), "AUTO", "2026-11-01");
        Resp put = call("PUT", "/platform/obligation-types/" + id, csadmin, v2);
        assertThat(put.status()).as(put.raw()).isEqualTo(200);
        assertThat(put.body().get("status").asText()).isEqualTo("DRAFT");
        // draft of the new version changes nothing
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_PGDAS").get("dueDate").asText()).isEqualTo("2026-12-21");
        confirm(put.body().get("id").asText());
        JsonNode line = line(board(fiscal, "2026-11"), simples, "QA_PGDAS");
        assertThat(line.get("status").asText()).as("the marking survives the new version").isEqualTo("DONE");
        assertThat(line.get("dueDate").asText()).as("the marked line shows its snapshot deadline, not v2's 25/12").isEqualTo("2026-12-21");
        assertThat(jdbc.queryForObject("SELECT due_date FROM company_obligations WHERE company_id = ?", java.sql.Date.class, simples).toString()).as("DB snapshot of the deadline kept").isEqualTo("2026-12-21");
        assertThat(jdbc.queryForObject("SELECT obligation_version FROM company_obligations WHERE company_id = ?", Integer.class, simples)).isEqualTo(1);
        assertThat(line.get("version").asLong()).isEqualTo(cur);
        assertThat(line.get("amount").asText()).isEqualTo("2000.00");
        // a different line (competence 2026-12) uses the new rule (25/01/2027 is Monday)
        assertThat(line(board(fiscal, "2026-12"), simples, "QA_PGDAS").get("dueDate").asText()).isEqualTo("2027-01-25");
        // and it can still be changed after the new version, with the version of the reading
        Resp after = call("PUT", url, fiscal, json.readTree("{\"status\":\"DONE\",\"amount\":\"2100.00\",\"version\":" + cur + "}"));
        assertThat(after.status()).as(after.raw()).isEqualTo(200);
        assertThat(count(simples)).as("one single row for (company, code, competence)").isEqualTo(1);
        // PENDING erases the marking (CT-14)
        Resp erased = call("PUT", url, fiscal, json.readTree("{\"status\":\"PENDING\",\"version\":" + after.body().get("version").asLong() + "}"));
        assertThat(erased.status()).as(erased.raw()).isEqualTo(200);
        assertThat(erased.body().get("version").isNull()).isTrue();
        assertThat(count(simples)).isZero();

        // CA-04: OPT_IN obligation + ALWAYS from 2026-11 -> shows in nov and dec, not in oct
        confirm(create(def("QA_DCTF", "FIXED_DAY", 15, "NEXT", List.of(), "OPT_IN", "2026-01-01")));
        assertThat(boardCodes(board(fiscal, "2026-11"), simples)).doesNotContain("QA_DCTF");
        String settings = "/companies/" + simples + "/obligation-settings";
        assertThat(call("PUT", settings, fiscal, json.readTree("{\"obligationCode\":\"QA_DCTF\",\"mode\":\"ALWAYS\",\"fromCompetence\":\"2026-11\"}")).status()).as("FISCAL cannot write").isEqualTo(403);
        Resp always = call("PUT", settings, admin, json.readTree("{\"obligationCode\":\"QA_DCTF\",\"mode\":\"ALWAYS\",\"fromCompetence\":\"2026-11\"}"));
        assertThat(always.status()).as(always.raw()).isEqualTo(200);
        assertThat(call("GET", settings, fiscal, null).status()).isEqualTo(200);
        assertThat(boardCodes(board(fiscal, "2026-11"), simples)).contains("QA_DCTF");
        assertThat(boardCodes(board(fiscal, "2026-12"), simples)).contains("QA_DCTF");
        assertThat(boardCodes(board(fiscal, "2026-10"), simples)).doesNotContain("QA_DCTF");
        // a retroactive NEVER keeps the marked line (spec FM-RN-03)
        assertThat(call("PUT", "/fiscal/month-closing/" + simples + "/obligations/QA_DCTF?competence=2026-11", fiscal, json.readTree("{\"status\":\"DONE\"}")).status()).isEqualTo(200);
        assertThat(call("PUT", settings, admin, json.readTree("{\"obligationCode\":\"QA_DCTF\",\"mode\":\"NEVER\",\"fromCompetence\":\"2026-11\"}")).status()).isEqualTo(200);
        JsonNode nov = line(board(fiscal, "2026-11"), simples, "QA_DCTF");
        assertThat(nov.get("status").asText()).isEqualTo("DONE");
        assertThat(boardCodes(board(fiscal, "2026-12"), simples)).as("unmarked lines follow the NEVER").doesNotContain("QA_DCTF");
        assertThat(sheet(fiscal, simples, "2026-11").get("obligations").toString()).contains("QA_DCTF");
        // mode null removes the setting that starts there; the marked line stays even if the obligation no longer applies (OPT_IN without setting)
        assertThat(call("PUT", settings, admin, json.readTree("{\"obligationCode\":\"QA_DCTF\",\"mode\":null,\"fromCompetence\":\"2026-11\"}")).status()).isEqualTo(200);
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_DCTF").get("status").asText()).isEqualTo("DONE");
        assertThat(boardCodes(board(fiscal, "2026-12"), simples)).doesNotContain("QA_DCTF");
        // retroactive NEVER (from before the marking) on a marked line
        assertThat(call("PUT", settings, admin, json.readTree("{\"obligationCode\":\"QA_DCTF\",\"mode\":\"NEVER\",\"fromCompetence\":\"2026-10\"}")).status()).isEqualTo(200);
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_DCTF").get("status").asText()).isEqualTo("DONE");
        // unknown obligation code in the setting
        assertThat(call("PUT", settings, admin, json.readTree("{\"obligationCode\":\"NAO_EXISTE\",\"mode\":\"ALWAYS\"}")).status()).isIn(400, 404);
    }

    // ================================================================== pendencies

    @Test
    void overdueAndDueSoonPendenciesAppearAndGoAway() throws Exception {
        confirm(create(def("QA_PGDAS", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), "AUTO", "2026-01-01")));
        // boundary of the deadline 21/12 (CA-08): 21/12 23:59 Recife is DUE_SOON, 22/12 00:00 is OVERDUE
        clock.set(LocalDateTime.of(2026, 12, 21, 23, 59));
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_PGDAS").get("status").asText()).isEqualTo("DUE_SOON");
        clock.set(LocalDateTime.of(2026, 12, 22, 0, 0));
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_PGDAS").get("status").asText()).isEqualTo("OVERDUE");
        // CT-12: 3 business days -> 16/12 DUE_SOON, 15/12 PENDING
        clock.set(LocalDateTime.of(2026, 12, 16, 8, 0));
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_PGDAS").get("status").asText()).isEqualTo("DUE_SOON");
        clock.set(LocalDateTime.of(2026, 12, 15, 23, 59));
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_PGDAS").get("status").asText()).isEqualTo("PENDING");

        clock.set(LocalDateTime.of(2026, 12, 18, 9, 0));
        assertThat(call("POST", "/pendencias/atualizar?companyId=" + simples, admin, null).status()).isEqualTo(200);
        assertThat(pendencies(simples, "OBLIGATION_DUE_SOON")).isEqualTo(1);
        assertThat(pendencies(simples, "OBLIGATION_OVERDUE")).isZero();
        clock.set(LocalDateTime.of(2026, 12, 22, 9, 0));
        call("POST", "/pendencias/atualizar?companyId=" + simples, admin, null);
        assertThat(pendencies(simples, "OBLIGATION_OVERDUE")).isEqualTo(1);
        assertThat(pendencies(simples, "OBLIGATION_DUE_SOON")).as("moved to overdue").isZero();
        JsonNode list = call("GET", "/pendencias?companyId=" + simples + "&type=OBLIGATION_OVERDUE", admin, null).body();
        assertThat(list.at("/content/0/detail").asText() + list.at("/content/0/title").asText()).doesNotContain("11222333000");
        assertThat(call("PUT", "/fiscal/month-closing/" + simples + "/obligations/QA_PGDAS?competence=2026-11", fiscal, json.readTree("{\"status\":\"DONE\"}")).status()).isEqualTo(200);
        call("POST", "/pendencias/atualizar?companyId=" + simples, admin, null);
        assertThat(pendencies(simples, "OBLIGATION_OVERDUE")).isZero();
    }

    private int pendencies(String company, String type) throws Exception {
        Resp r = call("GET", "/pendencias?companyId=" + company + "&type=" + type + "&size=50", admin, null);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body().get("content").size();
    }

    // ================================================================== isolation, permissions, blocked, 401

    @Test
    void isolationPermissionsAndInputs() throws Exception {
        confirm(create(def("QA_PGDAS", "FIXED_DAY", 20, "NEXT", List.of(), "AUTO", "2026-01-01")));
        String foreign = otherCompany;
        String pd = "/fiscal/month-closing/";
        String list = "/fiscal/month-closing";
        List<String[]> routes = List.of(
                new String[]{"GET", pd + "%s?competence=2026-11", null},
                new String[]{"PUT", pd + "%s/obligations/QA_PGDAS?competence=2026-11", "{\"status\":\"DONE\"}"},
                new String[]{"GET", "/companies/%s/obligation-settings", null},
                new String[]{"PUT", "/companies/%s/obligation-settings", "{\"obligationCode\":\"QA_PGDAS\",\"mode\":\"NEVER\"}"});
        for (String[] route : routes) {
            for (String id : List.of(foreign, UUID.randomUUID().toString())) {
                String path = route[1].formatted(id);
                String t = route[0].equals("PUT") && path.contains("obligation-settings") ? admin : fiscal;
                Resp r = call(route[0], path, t, route[2] == null ? null : json.readTree(route[2]));
                assertThat(r.status()).as(route[0] + " " + path).isEqualTo(404);
            }
            assertThat(call(route[0], route[1].formatted(simples), null, route[2] == null ? null : json.readTree(route[2])).status()).as("401 " + route[1]).isEqualTo(401);
        }
        assertThat(call("GET", list, null, null).status()).isEqualTo(401);
        assertThat(call("GET", "/obligation-types", null, null).status()).isEqualTo(401);
        assertThat(call("GET", "/platform/obligation-types", null, null).status()).isEqualTo(401);
        assertThat(call("GET", "/platform/holidays?year=2026", null, null).status()).isEqualTo(401);
        assertThat(count(foreign)).isZero();
        // the other firm's ADMIN sees its own company, not ours
        assertThat(call("GET", pd + simples + "?competence=2026-11", adminB, null).status()).isEqualTo(404);
        assertThat(call("PUT", "/companies/" + simples + "/obligation-settings", adminB, json.readTree("{\"obligationCode\":\"QA_PGDAS\",\"mode\":\"NEVER\"}")).status()).isEqualTo(404);
        assertThat(call("GET", pd + otherCompany + "?competence=2026-11", adminB, null).status()).isEqualTo(200);
        // FISCAL outside the portfolio: 404; the board lists only the portfolio
        assertThat(call("GET", pd + presumido + "?competence=2026-11", fiscal, null).status()).isEqualTo(404);
        assertThat(call("PUT", pd + presumido + "/obligations/QA_PGDAS?competence=2026-11", fiscal, json.readTree("{\"status\":\"DONE\"}")).status()).isEqualTo(404);
        assertThat(ids(board(fiscal, "2026-11"))).containsExactly(simples);
        assertThat(ids(board(admin, "2026-11"))).containsExactlyInAnyOrder(simples, presumido);
        assertThat(ids(board(adminB, "2026-11"))).containsExactly(otherCompany);
        // admin of the firm in the platform routes: 403; platform admin works
        assertThat(call("GET", "/platform/obligation-types", admin, null).status()).isEqualTo(403);
        assertThat(call("POST", "/platform/obligation-types", admin, def("QA_X", "FIXED_DAY", 5, "NEXT", List.of(), "AUTO", "2026-01-01")).status()).isEqualTo(403);
        assertThat(call("GET", "/platform/holidays?year=2026", fiscal, null).status()).isEqualTo(403);
        assertThat(call("GET", "/platform/obligation-types", csadmin, null).status()).isEqualTo(200);
        // PAYROLL profile
        int payrollRead = call("GET", list + "?competence=2026-11", payroll, null).status();
        int payrollWrite = call("PUT", pd + simples + "/obligations/QA_PGDAS?competence=2026-11", payroll, json.readTree("{\"status\":\"DONE\"}")).status();
        System.out.println("QA-PAYROLL read=" + payrollRead + " write=" + payrollWrite);
        assertThat(payrollWrite).as("PAYROLL write").isIn(403, 404);
        // nasty inputs: no 500, no leakage of other companies
        for (String search : List.of("%25", "%27%20OR%201%3D1%20--", "_", "%5C", "11222333", "Empresa%0D%0AX")) {
            Resp r = call("GET", list + "?competence=2026-11&search=" + search, fiscal, null);
            assertThat(r.status()).as("search=" + search).isEqualTo(200);
            assertThat(ids(r.body())).as("search=" + search).isSubsetOf(simples);
        }
        for (String q : List.of("competence=2026-11&size=0", "competence=2026-11&size=1000", "competence=2026-11&page=-1", "competence=abc",
                "competence=2026-11&status=BOGUS", "competence=2026-11&obligationCode=%27%3B%20DROP%20TABLE%20x", "competence=2026-11&regime=NOPE")) {
            Resp r = call("GET", list + "?" + q, fiscal, null);
            System.out.println("QA-INPUT " + q + " -> " + r.status() + " " + r.code());
            assertThat(r.status()).as(q + " -> " + r.raw()).isLessThan(500);
        }
        assertThat(call("GET", pd + "nao-e-uuid?competence=2026-11", fiscal, null).status()).isEqualTo(400);

        // blocked firm: reads 200, writes 403 error.firm.access.blocked
        jdbc.update("UPDATE firm_subscriptions SET status = 'BLOCKED' WHERE accounting_firm_id = ?", firmA);
        assertThat(call("GET", list + "?competence=2026-11", fiscal, null).status()).isEqualTo(200);
        Resp blocked = call("PUT", pd + simples + "/obligations/QA_PGDAS?competence=2026-11", fiscal, json.readTree("{\"status\":\"DONE\"}"));
        assertThat(blocked.status()).isEqualTo(403);
        assertThat(blocked.code()).isEqualTo("error.firm.access.blocked");
        assertThat(count(simples)).isZero();
        jdbc.update("UPDATE firm_subscriptions SET status = 'ACTIVE' WHERE accounting_firm_id = ?", firmA);
    }

    // ================================================================== sheet values x existing screens

    @Test
    void sheetValuesMatchTheExistingScreens() throws Exception {
        confirm(create(def("QA_PGDAS", "FIXED_DAY", 20, "NEXT", List.of("SIMPLES_NACIONAL"), "AUTO", "2026-01-01")));
        // Simples: 12 months of R$ 30.000 in goods + R$ 10.000 in services (RBT12 = 480.000) and the same in November (spec T1)
        for (int m = 1; m <= 12; m++) {
            LocalDate d = LocalDate.of(2026, 11, 10).minusMonths(m);
            nfe(simples, "OUTBOUND", "ISSUER", d, "30000.00", "5102");
            nfseProvided(simples, d, "10000.00");
        }
        nfe(simples, "OUTBOUND", "ISSUER", LocalDate.of(2026, 11, 10), "30000.00", "5102");
        nfseProvided(simples, LocalDate.of(2026, 11, 10), "10000.00");
        // retentions to pay (CT-16): two NFS-e taken with IRRF 15 + 30 and PIS/COFINS/CSLL
        nfseTaken(simples, LocalDate.of(2026, 11, 5), "15.00", "0.65", "3.00", "1.00");
        nfseTaken(simples, LocalDate.of(2026, 11, 6), "30.00", "1.30", "6.00", "2.00");
        nfe(presumido, "OUTBOUND", "ISSUER", LocalDate.of(2026, 11, 10), "100000.00", "5102");

        JsonNode assessment = call("GET", "/fiscal/apuracao/" + simples + "?month=2026-11", fiscal, null).body();
        JsonNode sheet = sheet(fiscal, simples, "2026-11");
        System.out.println("QA-SHEET " + sheet.toPrettyString());
        System.out.println("QA-ASSESSMENT " + assessment.toPrettyString());
        JsonNode lines = sheet.at("/blocks/simples/lines");
        List<JsonNode> das = new ArrayList<>();
        assessment.get("taxes").forEach(t -> {
            if (t.get("code").asText().startsWith("DAS")) {
                das.add(t);
            }
        });
        assertThat(das).isNotEmpty();
        for (JsonNode tax : das) {
            JsonNode match = null;
            for (JsonNode l : lines) {
                if (l.get("description").asText().equals(tax.get("label").asText())) {
                    match = l;
                }
            }
            assertThat(match).as("line for " + tax.get("code")).isNotNull();
            assertThat(new BigDecimal(match.get("amount").asText())).isEqualByComparingTo(tax.get("amount").decimalValue());
            assertThat(new BigDecimal(match.get("base").asText())).isEqualByComparingTo(tax.get("base").decimalValue());
            assertThat(new BigDecimal(match.get("rate").asText())).isEqualByComparingTo(tax.get("rate").decimalValue());
        }
        assertThat(new BigDecimal(sheet.get("estimatedTotalTaxes").asText())).isEqualByComparingTo(assessment.get("totalTaxes").decimalValue());
        assertThat(sheet.at("/blocks/simples/warnings/0").asText()).startsWith("Prévia pelas notas");
        assertThat(sheet.at("/blocks/presumido").isNull()).isTrue();

        // retentions block == retentions screen
        JsonNode screen = call("GET", "/retencoes?companyId=" + simples + "&competencia=2026-11", fiscal, null).body();
        System.out.println("QA-RETENCOES " + screen.toPrettyString());
        BigDecimal d1708 = null;
        BigDecimal d5952 = null;
        for (JsonNode l : sheet.at("/blocks/retentions/lines")) {
            if (l.get("description").asText().startsWith("DARF 1708")) {
                d1708 = new BigDecimal(l.get("amount").asText());
                assertThat(l.get("dueDate").asText()).isEqualTo("2026-12-18");
            }
            if (l.get("description").asText().startsWith("DARF 5952")) {
                d5952 = new BigDecimal(l.get("amount").asText());
                assertThat(l.get("dueDate").asText()).isEqualTo("2026-12-18");
            }
        }
        assertThat(d1708).isEqualByComparingTo("45.00");
        assertThat(d5952).isEqualByComparingTo("13.95");

        // Presumido block: PIS and COFINS, never IRPJ/CSLL (CA-14)
        JsonNode other = sheet(admin, presumido, "2026-11");
        System.out.println("QA-PRESUMIDO " + other.toPrettyString());
        assertThat(other.at("/blocks/simples").isNull()).isTrue();
        JsonNode pl = other.at("/blocks/presumido/lines");
        assertThat(pl.size()).isGreaterThan(0);
        for (JsonNode l : pl) {
            assertThat(l.get("description").asText()).containsAnyOf("PIS", "COFINS").doesNotContain("IRPJ").doesNotContain("CSLL");
        }
        JsonNode presAssessment = call("GET", "/fiscal/apuracao/" + presumido + "?month=2026-11", admin, null).body();
        for (JsonNode tax : presAssessment.get("taxes")) {
            String code = tax.get("code").asText();
            if (code.contains("PIS") || code.contains("COFINS")) {
                boolean found = false;
                for (JsonNode l : pl) {
                    if (new BigDecimal(l.get("amount").asText()).compareTo(tax.get("amount").decimalValue()) == 0) {
                        found = true;
                    }
                }
                assertThat(found).as("assessment " + code + " in the sheet").isTrue();
            }
        }

        // Fronteira (CA-09, CT-09): extract 500/500 due 28/12 -> PAID_AT_SOURCE, due date from the extract
        confirm(create(def("QA_FRONT", "FROM_SOURCE", null, "NONE", List.of(), "AUTO", "2026-01-01")));
        assertThat(line(board(fiscal, "2026-11"), simples, "QA_FRONT").get("status").asText()).isEqualTo("NO_DEADLINE");
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, data_vencimento, icms_a_recolher, icms_pago, imported_at, imported_by,"
                + " deleted, created_by, created_date) VALUES (?, ?, '2026-11', '0001', '2026-12-28', 500.00, 500.00, ?, 'qa', 0, 'qa', ?)",
                UUID.randomUUID().toString(), simples, Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
        JsonNode front = line(board(fiscal, "2026-11"), simples, "QA_FRONT");
        assertThat(front.get("dueDate").asText()).isEqualTo("2026-12-28");
        assertThat(front.get("status").asText()).isEqualTo("PAID_AT_SOURCE");
        JsonNode fb = sheet(fiscal, simples, "2026-11").at("/blocks/fronteira");
        System.out.println("QA-FRONTEIRA " + fb.toPrettyString());
        assertThat(fb.isNull()).isFalse();
        assertThat(fb.toString()).contains("500.00");
    }

    // ================================================================== helpers

    private ObjectNode def(String code, String rule, Integer day, String nonBusiness, List<String> regimes, String mode, String validFrom) {
        ObjectNode n = json.createObjectNode();
        n.put("code", code).put("name", "QA " + code).put("kind", "DECLARATION").put("periodicity", "MONTHLY").put("dueRule", rule)
                .put("dueMonthOffset", 1).put("nonBusinessDayRule", nonBusiness).put("defaultMode", mode)
                .put("sourceReference", SRC).put("validFrom", validFrom);
        if (day != null) {
            n.put("dueDay", day);
        }
        n.putArray("regimes").addAll(regimes.stream().map(json.getNodeFactory()::stringNode).toList());
        return n;
    }

    private String create(ObjectNode def) throws Exception {
        Resp r = call("POST", "/platform/obligation-types", csadmin, def);
        assertThat(r.status()).as(r.raw()).isEqualTo(201);
        return r.body().get("id").asText();
    }

    private void confirm(String id) throws Exception {
        Resp r = call("POST", "/platform/obligation-types/" + id + "/confirm", csadmin, null);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        assertThat(r.body().get("status").asText()).isEqualTo("CONFIRMED");
    }

    private JsonNode board(String token, String competence) throws Exception {
        Resp r = call("GET", "/fiscal/month-closing?competence=" + competence + "&size=100", token, null);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body();
    }

    private JsonNode sheet(String token, String company, String competence) throws Exception {
        Resp r = call("GET", "/fiscal/month-closing/" + company + "?competence=" + competence, token, null);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body();
    }

    private static List<String> codes(JsonNode list) {
        List<String> out = new ArrayList<>();
        list.forEach(n -> out.add(n.get("code").asText()));
        return out;
    }

    private static List<String> ids(JsonNode board) {
        List<String> out = new ArrayList<>();
        board.get("content").forEach(r -> out.add(r.get("companyId").asText()));
        return out;
    }

    private static List<String> boardCodes(JsonNode board) {
        List<String> out = new ArrayList<>();
        board.get("content").forEach(r -> r.get("obligations").forEach(o -> out.add(o.get("code").asText())));
        return out;
    }

    private static List<String> boardCodes(JsonNode board, String company) {
        List<String> out = new ArrayList<>();
        board.get("content").forEach(r -> {
            if (r.get("companyId").asText().equals(company)) {
                r.get("obligations").forEach(o -> out.add(o.get("code").asText()));
            }
        });
        return out;
    }

    private static JsonNode line(JsonNode board, String company, String code) {
        for (JsonNode r : board.get("content")) {
            if (r.get("companyId").asText().equals(company)) {
                for (JsonNode o : r.get("obligations")) {
                    if (o.get("code").asText().equals(code)) {
                        return o;
                    }
                }
            }
        }
        throw new AssertionError(code + " not on the board of " + company + ": " + board);
    }

    private int count(String company) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM company_obligations WHERE company_id = ?", Integer.class, company);
    }

    private Resp call(String method, String path, String token, JsonNode body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        b.header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(r.statusCode(), r.body(), json);
    }

    private String token(String login) throws Exception {
        String full = CSADMIN.equals(login) ? login : prefix + login;
        String auth = Base64.getEncoder().encodeToString((full + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/auth"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    // ---- fixtures (fictitious)

    private void cleanCatalog() {
        jdbc.update("DELETE o FROM company_obligations o JOIN obligation_types t ON t.id = o.obligation_type_id WHERE t.code LIKE 'QA\\_%'");
        jdbc.update("DELETE FROM company_obligation_settings WHERE obligation_code LIKE 'QA\\_%'");
        jdbc.update("DELETE FROM obligation_types WHERE code LIKE 'QA\\_%'");
        jdbc.update("DELETE FROM calendar_holidays WHERE name LIKE 'QA %'");
    }

    private String firm(String name, String status) {
        String id = UUID.randomUUID().toString();
        rawFirm(id, name + " " + prefix, status);
        firms.add(id);
        return id;
    }

    private void rawFirm(String id, String name, String status) {
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now, name);
        if (status != null) {
            jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                    + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, status, now);
        }
    }

    private String company(String firm, String name, String cnpj, String regime) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf, tax_regime_type)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE', ?)", id, now, firm, document, name, regime);
        return id;
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')", document, now, digits(11));
        String full = CSADMIN.equals(login) ? login : prefix + login;
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login, name, email, password)"
                        + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)", id, now, profile, firm, document, full, "Pessoa " + login + " Ficticia",
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void portfolio(String user, String company) {
        jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by) VALUES (?, ?, 'MEMBER', 0, ?, 'qa')",
                user, company, Timestamp.valueOf(NOW));
    }

    private static final String DOC_COLS = "INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
            + " access_key, model, number, xml_file_path, direction, status, issue_date, company_role, metadata_version,"
            + " issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type, recipient_name, total_amount";

    private void nfe(String company, String direction, String role, LocalDate day, String total, String cfop) {
        String id = UUID.randomUUID().toString();
        jdbc.update(DOC_COLS + ") VALUES (?, 0, ?, 'qa', 'NFE', 'SIEG', ?, ?, '55', ?, 'xml/qa.xml', ?, 'AUTHORIZED', ?, ?, 6,"
                        + " '11222333000181', 'CNPJ', 'Fornecedor Ficticio', '44555666000199', 'CNPJ', 'Cliente Ficticio', ?)",
                id, Timestamp.valueOf(NOW), company, digits(44), String.valueOf(RANDOM.nextInt(900000)), direction,
                Timestamp.valueOf(day.atTime(10, 0)), role, new BigDecimal(total));
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, cfop, total_amount) VALUES (?, ?, 1, ?, ?)",
                UUID.randomUUID().toString(), id, cfop, new BigDecimal(total));
    }

    private void nfseProvided(String company, LocalDate day, String total) {
        jdbc.update(DOC_COLS + ", nfse_competence, iss_withheld) VALUES (?, 0, ?, 'qa', 'NFSE', 'SIEG', ?, ?, NULL, ?, 'xml/qa.xml', 'OUTBOUND', 'AUTHORIZED', ?,"
                        + " 'ISSUER', 6, '11222333000181', 'CNPJ', 'Prestador Ficticio', '44555666000199', 'CNPJ', 'Tomador Ficticio', ?, ?, 0)",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), company, "NFSE-" + digits(20), String.valueOf(RANDOM.nextInt(900000)),
                Timestamp.valueOf(day.atTime(10, 0)), new BigDecimal(total), java.sql.Date.valueOf(day));
    }

    private void nfseTaken(String company, LocalDate day, String irrf, String pis, String cofins, String csll) {
        jdbc.update(DOC_COLS + ", nfse_competence, iss_withheld, nfse_pis_cofins_withheld, withheld_irrf_amount, pis_amount, cofins_amount, withheld_csll_amount)"
                        + " VALUES (?, 0, ?, 'qa', 'NFSE', 'SIEG', ?, ?, NULL, ?, 'xml/qa.xml', 'INBOUND', 'AUTHORIZED', ?, 'TAKER', 6, '44555666000199', 'CNPJ',"
                        + " 'Prestador Ficticio', '11222333000181', 'CNPJ', 'Tomador Ficticio', 1000.00, ?, 0, 1, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), company, "NFSE-" + digits(20), String.valueOf(RANDOM.nextInt(900000)),
                Timestamp.valueOf(day.atTime(10, 0)), java.sql.Date.valueOf(day), new BigDecimal(irrf), new BigDecimal(pis), new BigDecimal(cofins), new BigDecimal(csll));
    }

    private void removeFirm(String firm) {
        List<String> companies = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        for (String c : companies) {
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", c);
            jdbc.update("DELETE n FROM efisco_extract_notes n JOIN efisco_extracts e ON e.id = n.extract_id WHERE e.company_id = ?", c);
            for (String table : List.of("company_obligations", "company_obligation_settings", "efisco_extracts", "fiscal_document_sources", "fiscal_documents",
                    "company_tax_regimes", "users_companies", "retention_reviews", "assessment_month_cfop_totals", "assessment_month_totals",
                    "assessment_summary_changes", "assessment_summary_companies", "pendencies", "subscriptions")) {
                jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", c);
            }
        }
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> u : users) {
            for (String table : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings", "password_reset_tokens",
                    "user_access_profiles", "users_companies")) {
                jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", u.get("id"));
            }
        }
        List<String> docs = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        for (String d : docs) {
            jdbc.update("DELETE FROM documents WHERE id = ?", d);
        }
        for (Map<String, Object> u : users) {
            jdbc.update("DELETE FROM documents WHERE id = ?", u.get("document_id"));
        }
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    static String cnpj(String root, String establishment) {
        String base = root + establishment;
        int[] w1 = {5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int[] w2 = {6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int d1 = check(base, w1);
        int d2 = check(base + d1, w2);
        return base + d1 + d2;
    }

    private static int check(String digits, int[] weights) {
        int sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += (digits.charAt(i) - '0') * weights[i];
        }
        int rest = sum % 11;
        return rest < 2 ? 0 : 11 - rest;
    }

    private static String digits(int length) {
        StringBuilder v = new StringBuilder();
        for (int i = 0; i < length; i++) {
            v.append(RANDOM.nextInt(10));
        }
        return v.toString();
    }
}
