package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The state portal outbound capture end to end (spec 2026-12-04, CA-PES-03, 04, 06, 07, 08, 11, 17, 17c) with fictitious
 * e-Fisco packages: the import routed to the issuer with the origin STATE_PORTAL_PE and no duplicate by key, the counts
 * of the ignored files, the limits, the isolation by firm and portfolio, the coverage and the panel channel, the
 * collector's round (plan, atomic daily quota, missing keys, days, finish) and the session telemetry. The firm enters by
 * {@code TAXIFY_STATE_PORTAL_FIRMS} (the catalog off). Only against a local MySQL.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.state-portal.import-enabled=true", "taxify.state-portal.ufs=PE",
        "taxify.state-portal.collector.enabled=true", "taxify.state-portal.collector.require-linked-list=false"})
class StatePortalIntegrationTest {

    private static final String BASE = "/api/v1";
    private static final String SP = BASE + "/integrations/state-portal";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final Random RANDOM = new Random();
    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    private static final String ALFA = NsuXmls.E1;
    private static final String BETA = NsuXmls.E2;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private StatePortalProperties properties;

    private final List<String> firms = new ArrayList<>();
    private final String prefix = "itsp" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    private String firmA;
    private String firmB;
    private String alfa;
    private String beta;
    private String fiscal;
    private LocalDate issued;

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        firmA = firm("Escritorio Saidas A");
        firmB = firm("Escritorio Saidas B");
        properties.setFirms(List.of(firmA));
        String plan = plan(firmA, PlanServiceEnum.FISCAL_XML_IMPORT);
        alfa = company(firmA, plan, ALFA, "Alfa Comercio Ficticio", "PE");
        beta = company(firmA, plan, BETA, "Beta Servicos Ficticios", "PE");
        user(firmA, "admin.a", "ADMIN", null);
        fiscal = user(firmA, "fiscal.a", "EMPLOYEE", "FISCAL");
        portfolio(fiscal, alfa);
        user(firmB, "admin.b", "ADMIN", null);
        issued = LocalDate.now(RECIFE).minusDays(3);
    }

    @AfterEach
    void tearDown() {
        properties.setFirms(List.of());
        properties.getCollector().setMaxRequestsPerDay(3000);
        firms.forEach(this::removeFirm);
        firms.clear();
    }

    @Test
    void ca03ca04TheImportRoutesToTheIssuerCountsTheIgnoredAndNeverDuplicates() throws Exception {
        String admin = token("admin.a");
        byte[] zip = zip(Map.of(
                key(ALFA, 1) + ".xml", note("55", ALFA, 1),
                key(ALFA, 2) + ".xml", note("55", ALFA, 2),
                key(ALFA, 3) + ".xml", note("55", ALFA, 3),
                "a_cteAtz.xml", "<cte/>".getBytes(StandardCharsets.UTF_8),
                "b_cteAtz.xml", "<cte/>".getBytes(StandardCharsets.UTF_8),
                "c_RegPassag.xml", "<reg/>".getBytes(StandardCharsets.UTF_8),
                key(NsuXmls.OUTSIDER, 4) + ".xml", note("55", NsuXmls.OUTSIDER, 4)));

        JsonNode first = body(call(auth(upload("PE", zip), admin)), 200);

        assertThat(first.at("/totals/stored").asInt()).isEqualTo(3);
        assertThat(first.at("/totals/ignoredCteAuthorized").asInt()).isEqualTo(2);
        assertThat(first.at("/totals/ignoredPassageRecord").asInt()).isEqualTo(1);
        assertThat(first.at("/totals/notRegistered").asInt()).isEqualTo(1);
        assertThat(first.at("/totals/xmlRead").asInt()).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents d JOIN fiscal_document_sources s ON s.document_id = d.id"
                + " WHERE d.company_id = ? AND d.direction = 'OUTBOUND' AND s.source = 'STATE_PORTAL_PE'", Integer.class, alfa))
                .isEqualTo(3);

        // CA-PES-04: the same package again stores nothing new
        JsonNode again = body(call(auth(upload("PE", zip), admin)), 200);
        assertThat(again.at("/totals/stored").asInt()).isZero();
        assertThat(again.at("/totals/alreadyPresent").asInt()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, alfa))
                .isEqualTo(3);

        // the coverage, the history and the panel channel
        JsonNode coverage = body(call(auth(get(SP + "/coverage"), admin)), 200);
        JsonNode alfaRow = companyRow(coverage.get("content"), alfa);
        assertThat(alfaRow.get("status").asText()).isEqualTo("COVERED");
        assertThat(alfaRow.at("/models/0/model").asText()).isEqualTo("55");
        assertThat(alfaRow.at("/models/0/coveredUntil").asText()).isEqualTo(issued.toString());
        JsonNode history = body(call(auth(get(SP + "/imports"), admin)), 200);
        assertThat(history.get("totalElements").asInt()).isEqualTo(2);
        JsonNode panel = body(call(auth(get(BASE + "/capture-panel"), admin)), 200);
        JsonNode channel = panelRow(panel, alfa).at("/channels/STATE_PORTAL");
        assertThat(channel.get("status").asText()).isEqualTo("COVERED");
        assertThat(channel.get("mode").asText()).isEqualTo("ASSISTED");
        assertThat(body(call(auth(get(BASE + "/capture-panel?statePortalStatus=NEVER_IMPORTED"), admin)), 200)
                .at("/page/totalElements").asInt()).isZero();
    }

    @Test
    void ca07ca08TheFiscalOnlyReachesThePortfolioAndAnotherFirmIsOff() throws Exception {
        byte[] zip = zip(Map.of(key(ALFA, 11) + ".xml", note("55", ALFA, 11), key(BETA, 12) + ".xml", note("65", BETA, 12)));

        JsonNode result = body(call(auth(upload("PE", zip), token("fiscal.a"))), 200);

        assertThat(result.at("/totals/stored").asInt()).isEqualTo(1);
        assertThat(result.at("/totals/notInPortfolio").asInt()).isEqualTo(1);
        assertThat(result.toString()).doesNotContain(beta);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, beta)).isZero();
        JsonNode coverage = body(call(auth(get(SP + "/coverage"), token("fiscal.a"))), 200);
        assertThat(coverage.get("content")).hasSize(1);

        String other = token("admin.b");
        MvcResult off = call(auth(upload("PE", zip), other));
        assertThat(status(off)).isEqualTo(404);
        assertThat(code(off)).isEqualTo("error.stateportal.disabled");
        assertThat(code(call(auth(get(SP + "/coverage"), other)))).isEqualTo("error.stateportal.disabled");
        assertThat(code(call(auth(get(SP + "/" + "PE" + "/collection-plan"), other)))).isEqualTo("error.stateportal.disabled");
    }

    @Test
    void ca06TheLimitsAndTheUnknownState() throws Exception {
        String admin = token("admin.a");
        MvcResult empty = call(auth(multipart(SP + "/PE/imports"), admin));
        assertThat(status(empty)).isEqualTo(400);

        properties.setImportMaxFiles(1);
        try {
            MockMultipartHttpServletRequestBuilder two = multipart(SP + "/PE/imports");
            two.file(new MockMultipartFile("files", "a.zip", "application/zip", zip(Map.of("x.xml", note("55", ALFA, 21)))));
            two.file(new MockMultipartFile("files", "b.zip", "application/zip", zip(Map.of("y.xml", note("55", ALFA, 22)))));
            MvcResult tooMany = call(auth(two, admin));
            assertThat(status(tooMany)).isEqualTo(400);
            assertThat(code(tooMany)).isEqualTo("error.stateportal.import.too.many.files");
            assertThat(json.readTree(tooMany.getResponse().getContentAsString()).get("maxFiles").asInt()).isEqualTo(1);
        } finally {
            properties.setImportMaxFiles(50);
        }

        MvcResult sp = call(auth(upload("SP", zip(Map.of("x.xml", note("55", ALFA, 23)))), admin));
        assertThat(status(sp)).isEqualTo(404);
        assertThat(code(sp)).isEqualTo("error.stateportal.provider.not.found");
        MvcResult broken = call(auth(upload("PE", "nao e zip".getBytes(StandardCharsets.UTF_8)), admin));
        assertThat(status(broken)).isIn(200, 400);
    }

    @Test
    void ca17TheCollectorRoundWithTheAtomicDailyQuota() throws Exception {
        String admin = token("admin.a");
        body(call(auth(upload("PE", zip(Map.of(key(ALFA, 31) + ".xml", note("55", ALFA, 31)))), admin)), 200);
        properties.getCollector().setMaxRequestsPerDay(30);

        JsonNode plan = body(call(auth(get(SP + "/PE/collection-plan?runType=MAIN&extensionVersion=0.1.0"), admin)), 200);
        String run = plan.get("collectionRunId").asText();
        assertThat(plan.at("/limits/dailyLimit").asInt()).isEqualTo(30);
        assertThat(plan.at("/limits/maxRequestsPerSession").isNull()).as("no ceiling per session by default").isTrue();
        assertThat(plan.get("items")).anySatisfy(item -> {
            assertThat(item.get("companyId").asText()).isEqualTo(alfa);
            assertThat(item.get("model").asText()).isEqualTo("55");
            assertThat(item.get("discovery").asBoolean()).isFalse();
        });
        // PES-RN-21 (QA 04/12): Beta has no history and still enters, weekly and after every model with history
        List<JsonNode> items = new ArrayList<>();
        plan.get("items").forEach(items::add);
        assertThat(items).anySatisfy(item -> {
            assertThat(item.get("companyId").asText()).isEqualTo(beta);
            assertThat(item.get("discovery").asBoolean()).isTrue();
            assertThat(item.get("preferredGranularity").asText()).isEqualTo("WEEK");
        });
        int lastWithHistory = -1;
        int firstDiscovery = items.size();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).get("discovery").asBoolean()) {
                firstDiscovery = Math.min(firstDiscovery, i);
            } else {
                lastWithHistory = i;
            }
        }
        assertThat(lastWithHistory).isLessThan(firstDiscovery);
        MvcResult second = call(auth(get(SP + "/PE/collection-plan"), admin));
        assertThat(status(second)).isEqualTo(409);
        assertThat(code(second)).isEqualTo("error.stateportal.collector.run.active");

        // CT-PES-17: parallel blocks never pass the daily limit
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Callable<MvcResult> quota = () -> {
                start.await();
                return call(auth(post(SP + "/collection-runs/" + run + "/quota").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requested\":25,\"usedSinceLast\":0}"), admin));
            };
            calls.add(pool.submit(quota));
        }
        start.countDown();
        int granted = 0;
        int refused = 0;
        for (Future<MvcResult> future : calls) {
            MvcResult result = future.get();
            if (status(result) == 200) {
                granted += json.readTree(result.getResponse().getContentAsString()).get("granted").asInt();
            } else {
                assertThat(status(result)).isEqualTo(429);
                assertThat(code(result)).isEqualTo("error.stateportal.collector.daily.limit");
                refused++;
            }
        }
        pool.shutdown();
        assertThat(granted).isEqualTo(30);
        assertThat(refused).isGreaterThanOrEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT requests FROM state_portal_collector_daily WHERE accounting_firm_id = ?",
                Integer.class, firmA)).isEqualTo(30);

        // CA-PES-17c: only the missing keys come back; the present one gains the origin
        String present = key(ALFA, 31);
        String missing = key(ALFA, 32);
        JsonNode keys = body(call(auth(post(SP + "/collection-runs/" + run + "/missing-keys").contentType(MediaType.APPLICATION_JSON)
                .content("{\"companyId\":\"" + alfa + "\",\"model\":\"55\",\"keys\":[\"" + present + "\",\"" + missing + "\"]}"), admin)), 200);
        assertThat(keys.get("missing")).hasSize(1);
        assertThat(keys.at("/missing/0").asText()).isEqualTo(missing);
        assertThat(keys.get("alreadyPresent").asInt()).isEqualTo(1);
        MvcResult outside = call(auth(post(SP + "/collection-runs/" + run + "/missing-keys").contentType(MediaType.APPLICATION_JSON)
                .content("{\"companyId\":\"" + UUID.randomUUID() + "\",\"model\":\"55\",\"keys\":[]}"), admin));
        assertThat(status(outside)).isEqualTo(404);

        // the import of the round and the days
        MockMultipartHttpServletRequestBuilder roundImport = upload("PE", zip(Map.of(missing + ".xml", note("55", ALFA, 32))));
        roundImport.header("X-Taxify-Collection-Run", run);
        body(call(auth(roundImport, admin)), 200);
        LocalDate yesterday = LocalDate.now(RECIFE).minusDays(1);
        JsonNode days = body(call(auth(post(SP + "/collection-runs/" + run + "/days").contentType(MediaType.APPLICATION_JSON)
                .content("{\"companyId\":\"" + alfa + "\",\"model\":\"55\",\"from\":\"" + yesterday.minusDays(6) + "\",\"to\":\""
                        + yesterday + "\",\"status\":\"DONE\",\"granularity\":\"WEEK\",\"listed\":2}"), admin)), 200);
        assertThat(days.get("days").asInt()).isEqualTo(7);

        JsonNode finished = body(call(auth(post(SP + "/collection-runs/" + run + "/finish").contentType(MediaType.APPLICATION_JSON)
                .content("{\"stopReason\":\"COMPLETED\",\"requests\":12,\"queries\":1,\"pages\":1,\"downloads\":1,\"unusedQuota\":18}"),
                admin)), 200);
        assertThat(finished.get("status").asText()).isEqualTo("FINISHED");
        assertThat(finished.get("daysDone").asInt()).isEqualTo(7);
        assertThat(finished.get("zipsAccepted").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT requests FROM state_portal_collector_daily WHERE accounting_firm_id = ?",
                Integer.class, firmA)).as("the unused quota goes back").isEqualTo(12);
        MvcResult late = call(auth(post(SP + "/collection-runs/" + run + "/quota").contentType(MediaType.APPLICATION_JSON)
                .content("{}"), admin));
        assertThat(code(late)).isEqualTo("error.stateportal.collector.run.finished");
        assertThat(body(call(auth(get(SP + "/collection-runs"), admin)), 200).get("totalElements").asInt()).isEqualTo(1);
    }

    @Test
    void theSessionTelemetryIsScopedByTheFirmAndSummarized() throws Exception {
        String admin = token("admin.a");
        LocalDateTime start = LocalDateTime.now(RECIFE).minusHours(3).withNano(0);
        for (int i = 0; i < 10; i++) {
            LocalDateTime started = start.plusMinutes(i);
            String body = "{\"sessionStartedAt\":\"" + iso(started) + "\",\"firstOkAt\":\"" + iso(started.plusMinutes(1))
                    + "\",\"lastOkAt\":\"" + iso(started.plusMinutes(30 + i * 5)) + "\",\"endedDetectedAt\":\""
                    + iso(started.plusMinutes(50 + i * 5)) + "\",\"endReason\":\"EXPIRED_LOGIN_PAGE\",\"requestsOk\":40,"
                    + "\"maxIdleMs\":30000,\"idleBeforeEndMs\":1200000,\"extensionVersion\":\"0.1.0\"}";
            assertThat(status(call(auth(post(SP + "/PE/session-stats").contentType(MediaType.APPLICATION_JSON).content(body),
                    admin)))).isEqualTo(204);
        }
        MvcResult bad = call(auth(post(SP + "/PE/session-stats").contentType(MediaType.APPLICATION_JSON)
                .content("{\"sessionStartedAt\":\"" + iso(start) + "\",\"endReason\":\"WHATEVER\"}"), admin));
        assertThat(status(bad)).isEqualTo(400);

        JsonNode summary = body(call(auth(get(SP + "/PE/session-stats/summary?days=7"), admin)), 200);

        assertThat(summary.get("sessions").asInt()).isEqualTo(10);
        assertThat(summary.at("/byEndReason/EXPIRED_LOGIN_PAGE").asInt()).isEqualTo(10);
        assertThat(summary.at("/expiry/kind").asText()).isEqualTo("IDLE");
        assertThat(summary.at("/expiry/estimateMinutes").asInt()).isEqualTo(20);
        assertThat(summary.at("/durationMinSeconds/median").asLong()).isEqualTo((30 + 4 * 5) * 60L);
        assertThat(code(call(auth(get(SP + "/PE/session-stats/summary"), token("admin.b")))))
                .isEqualTo("error.stateportal.disabled");
    }

    @Test
    void pes23TheCollectorTokenOnlyReachesTheExtensionRoutesUntilRevoked() throws Exception {
        String admin = token("admin.a");
        body(call(auth(upload("PE", zip(Map.of(key(ALFA, 41) + ".xml", note("55", ALFA, 41)))), admin)), 200);
        JsonNode issued = body(call(auth(post(SP + "/PE/collector-token"), admin)), 200);
        String collector = issued.get("token").asText();
        assertThat(issued.get("expiresAt").asText()).isNotBlank();

        JsonNode plan = body(call(auth(get(SP + "/PE/collection-plan?runType=MANUAL"), collector)
                .header("X-Taxify-Extension-Version", "0.1.0")), 200);
        String run = plan.get("collectionRunId").asText();
        assertThat(plan.at("/limits/sessionCapEnabled").asBoolean()).isFalse();
        assertThat(plan.at("/schedule/intradayWindowEnabled").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT extension_version FROM state_portal_collection_runs WHERE id = ?", String.class, run))
                .isEqualTo("0.1.0");
        body(call(auth(post(SP + "/collection-runs/" + run + "/quota").contentType(MediaType.APPLICATION_JSON)
                .content("{\"requested\":5}"), collector)), 200);
        MvcResult outside = call(auth(get(SP + "/coverage"), collector));
        assertThat(status(outside)).isEqualTo(403);
        assertThat(status(call(auth(post(SP + "/PE/collector-token"), collector)))).isEqualTo(403);
        // the finish does not revoke it (PES-RN-27: the day's rounds share the token)
        body(call(auth(post(SP + "/collection-runs/" + run + "/finish").contentType(MediaType.APPLICATION_JSON)
                .content("{\"stopReason\":\"COMPLETED\"}"), collector)), 200);
        String second = body(call(auth(get(SP + "/PE/collection-plan"), collector)), 200).get("collectionRunId").asText();
        body(call(auth(post(SP + "/collection-runs/" + second + "/finish").contentType(MediaType.APPLICATION_JSON)
                .content("{\"stopReason\":\"STOPPED_BY_USER\"}"), collector)), 200);

        assertThat(status(call(auth(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(
                SP + "/PE/collector-token"), admin)))).isEqualTo(204);
        MvcResult revoked = call(auth(get(SP + "/PE/collection-plan"), collector));
        assertThat(status(revoked)).isEqualTo(401);
        assertThat(code(revoked)).isEqualTo("error.auth.session.expired");
        assertThat(status(call(auth(get(SP + "/coverage"), admin)))).as("the user's token is untouched").isEqualTo(200);
    }

    @Test
    void theHeartbeatTheOwnerAndTheQuotaGivenBackToItsDay() throws Exception {
        String admin = token("admin.a");
        body(call(auth(upload("PE", zip(Map.of(key(ALFA, 51) + ".xml", note("55", ALFA, 51)))), admin)), 200);
        user(firmA, "admin2.a", "ADMIN", null);
        String run = body(call(auth(get(SP + "/PE/collection-plan"), admin)), 200).get("collectionRunId").asText();

        // the extension waits for the captcha: requested=0 only moves the heartbeat, no quota is taken
        jdbc.update("UPDATE state_portal_collection_runs SET heartbeat_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now(RECIFE).minusMinutes(4)), run);
        JsonNode beat = body(call(auth(post(SP + "/collection-runs/" + run + "/quota").contentType(MediaType.APPLICATION_JSON)
                .content("{\"requested\":0}"), admin)), 200);
        assertThat(beat.get("granted").asInt()).isZero();
        assertThat(beat.get("requestsUsedToday").asInt()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM state_portal_collector_daily WHERE accounting_firm_id = ?",
                Integer.class, firmA)).isZero();
        // a new plan (another tab) does not abandon a run with a recent heartbeat
        assertThat(code(call(auth(get(SP + "/PE/collection-plan"), admin)))).isEqualTo("error.stateportal.collector.run.active");
        assertThat(jdbc.queryForObject("SELECT status FROM state_portal_collection_runs WHERE id = ?", String.class, run))
                .isEqualTo("STARTED");

        // another user of the same firm never reaches the run
        String other = token("admin2.a");
        assertThat(status(call(auth(post(SP + "/collection-runs/" + run + "/quota").contentType(MediaType.APPLICATION_JSON)
                .content("{\"requested\":5}"), other)))).isEqualTo(404);
        assertThat(status(call(auth(post(SP + "/collection-runs/" + run + "/finish").contentType(MediaType.APPLICATION_JSON)
                .content("{\"stopReason\":\"COMPLETED\"}"), other)))).isEqualTo(404);

        // the quota granted "yesterday" goes back to yesterday, never to today
        body(call(auth(post(SP + "/collection-runs/" + run + "/quota").contentType(MediaType.APPLICATION_JSON)
                .content("{\"requested\":20}"), admin)), 200);
        LocalDate today = LocalDate.now(RECIFE);
        jdbc.update("UPDATE state_portal_collector_daily SET day = ? WHERE accounting_firm_id = ?", Date.valueOf(today.minusDays(1)), firmA);
        jdbc.update("UPDATE state_portal_collection_runs SET quota_day = ? WHERE id = ?", Date.valueOf(today.minusDays(1)), run);
        jdbc.update("INSERT INTO state_portal_collector_daily (accounting_firm_id, day, requests) VALUES (?, ?, 7)", firmA,
                Date.valueOf(today));
        body(call(auth(post(SP + "/collection-runs/" + run + "/finish").contentType(MediaType.APPLICATION_JSON)
                .content("{\"stopReason\":\"LOGGED_OUT\",\"requests\":5,\"unusedQuota\":15}"), admin)), 200);
        assertThat(jdbc.queryForObject("SELECT requests FROM state_portal_collector_daily WHERE accounting_firm_id = ? AND day = ?",
                Integer.class, firmA, Date.valueOf(today.minusDays(1)))).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT requests FROM state_portal_collector_daily WHERE accounting_firm_id = ? AND day = ?",
                Integer.class, firmA, Date.valueOf(today))).isEqualTo(7);
    }

    @Test
    void theFiscalOnlyAsksKeysOfHisPortfolio() throws Exception {
        String fiscalToken = token("fiscal.a");
        body(call(auth(upload("PE", zip(Map.of(key(ALFA, 61) + ".xml", note("55", ALFA, 61)))), fiscalToken)), 200);
        String run = body(call(auth(get(SP + "/PE/collection-plan"), fiscalToken)), 200).get("collectionRunId").asText();
        jdbc.update("DELETE FROM users_companies WHERE user_id = ?", fiscal);

        MvcResult result = call(auth(post(SP + "/collection-runs/" + run + "/missing-keys").contentType(MediaType.APPLICATION_JSON)
                .content("{\"companyId\":\"" + alfa + "\",\"model\":\"55\",\"keys\":[\"" + key(ALFA, 61) + "\"]}"), fiscalToken));

        assertThat(status(result)).as("out of the portfolio since the plan").isEqualTo(404);
    }

    // ================================================================== fixtures

    private byte[] note(String model, String issuer, int number) {
        return NsuXmls.nfe(model, issuer, null, issued + "T10:00:00-03:00", number, "5102", "100.00");
    }

    private static String key(String issuer, int number) {
        return NsuXmls.key(issuer, "2611", "55", number);
    }

    private static byte[] zip(Map<String, byte[]> entries) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            for (Map.Entry<String, byte[]> entry : new LinkedHashMap<>(entries).entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return buffer.toByteArray();
    }

    private static MockMultipartHttpServletRequestBuilder upload(String uf, byte[] zip) {
        MockMultipartHttpServletRequestBuilder request = multipart(SP + "/" + uf + "/imports");
        request.file(new MockMultipartFile("files", "efisco.zip", "application/zip", zip));
        return request;
    }

    private static String iso(LocalDateTime value) {
        return value.atZone(RECIFE).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private String firm(String name) {
        String id = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', ?)", id, now,
                name + " " + prefix);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), id, now);
        firms.add(id);
        return id;
    }

    private String plan(String firm, PlanServiceEnum... services) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano Teste', ?)",
                id, Timestamp.valueOf(LocalDateTime.now()), firm);
        for (PlanServiceEnum service : services) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    private String company(String firm, String plan, String cnpj, String name, String uf) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, 1, ?)", id, now, firm, document, name, uf);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                        + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                Date.valueOf(LocalDate.now().minusYears(1)), Date.valueOf(LocalDate.now().plusYears(1)), id, plan);
        return id;
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CPF')",
                document, now, String.format("%011d", RANDOM.nextLong(1_000_000_000L, 99_999_999_999L)));
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'it', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, prefix + login, "Pessoa Ficticia", login + "." + prefix + "@exemplo.test",
                passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void portfolio(String user, String company) {
        jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'MEMBER', 0, ?, 'it')", user, company, Timestamp.valueOf(LocalDateTime.now()));
    }

    private void removeFirm(String firm) {
        for (String table : List.of("state_portal_collector_tokens", "state_portal_imports", "state_portal_coverage", "state_portal_linked_companies",
                "state_portal_linked_sync", "state_portal_collection_runs", "state_portal_collector_daily",
                "state_portal_collection_days", "state_portal_session_telemetry")) {
            jdbc.update("DELETE FROM " + table + " WHERE accounting_firm_id = ?", firm);
        }
        List<String> companies = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        for (String company : companies) {
            List<String> documents = jdbc.queryForList("SELECT id FROM fiscal_documents WHERE company_id = ?", String.class, company);
            for (String document : documents) {
                for (String table : List.of("fiscal_document_sources", "fiscal_document_items", "fiscal_document_events")) {
                    try {
                        jdbc.update("DELETE FROM " + table + " WHERE document_id = ?", document);
                    } catch (RuntimeException ignored) {
                        // a table without document_id
                    }
                }
            }
            for (String table : List.of("fiscal_document_events", "fiscal_documents", "capture_stage_status", "subscriptions",
                    "users_companies")) {
                try {
                    jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", company);
                } catch (RuntimeException ignored) {
                    // a table without company_id
                }
            }
        }
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
        }
        jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firm);
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> user : users) {
            jdbc.update("DELETE FROM user_access_profiles WHERE user_id = ?", user.get("id"));
            jdbc.update("DELETE FROM users_companies WHERE user_id = ?", user.get("id"));
        }
        List<String> companyDocuments = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?",
                String.class, firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        companyDocuments.forEach(id -> jdbc.update("DELETE FROM documents WHERE id = ?", id));
        users.forEach(user -> jdbc.update("DELETE FROM documents WHERE id = ?", user.get("document_id")));
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    // ================================================================== HTTP

    private String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((prefix + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        MvcResult result = mvc.perform(post(BASE + "/auth").contentType(MediaType.APPLICATION_JSON)
                .content("{\"auth\":\"" + auth + "\"}")).andReturn();
        assertThat(result.getResponse().getStatus()).as("login " + login).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    private static <B extends AbstractMockHttpServletRequestBuilder<B>> B auth(B request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private MvcResult call(RequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn();
    }

    private JsonNode body(MvcResult result, int expected) throws Exception {
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(status(result)).as(raw).isEqualTo(expected);
        return json.readTree(raw);
    }

    private String code(MvcResult result) throws Exception {
        JsonNode body = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return body.has("code") ? body.get("code").asText() : null;
    }

    private static int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    private static JsonNode companyRow(JsonNode content, String companyId) {
        for (JsonNode row : content) {
            if (row.get("companyId").asText().equals(companyId)) {
                return row;
            }
        }
        throw new AssertionError("company not in the list");
    }

    private static JsonNode panelRow(JsonNode panel, String companyId) {
        return companyRow(panel.at("/page/content"), companyId);
    }
}
