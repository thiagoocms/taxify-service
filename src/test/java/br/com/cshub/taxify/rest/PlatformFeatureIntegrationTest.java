package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.FeatureFlagsProperties;
import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.service.feature.FeatureService;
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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The feature console (spec 2026-11-29-rollout-funcionalidades-mvp, ROM-RN-03, 04, 08, 11, 13; CA-04, CA-05, CA-07,
 * CA-10, CA-12, CA-13; CT-11 to CT-18, CT-22) end to end on the local MySQL. CT-11 follows Tony's decision P-ROM-02 b:
 * a non-owner admin turns the calculator's kill switch on (200) but not off (403). Fictitious firms and users, removed
 * after each test; the catalog is put back as the seed left it.
 */
@TaxifySpringBootTest
@Import(FeatureFlagsItConfig.class)
@TestPropertySource(properties = {FeatureFlagsItConfig.PROPERTY_ADMINS, FeatureFlagsItConfig.PROPERTY_OWNERS,
        FeatureFlagsItConfig.PROPERTY_FIRM})
class PlatformFeatureIntegrationTest {

    static final String FEATURES = BASE + "/platform/features";
    static final String CALC = FEATURES + "/" + FeatureKeys.IBS_CBS_CALCULATOR;
    static final String CTE = FEATURES + "/" + FeatureKeys.MENU_CTE;
    static final String REASON = "Piloto com escritórios fictícios";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private FeatureFlagsProperties flagsProperties;
    @Autowired
    private IbsCbsSimulationProperties simulationProperties;
    @Autowired
    private FeatureService featureService;
    @Autowired
    private MutableClock clock;

    private ReformItSupport it;
    private String owner;
    private String admin;
    private String csHubEmployee;
    private String firmAdminA;
    private String firmA;
    private String firmB;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, FeatureFlagsItConfig.NOW, "itrom");
        it.assumeLocalDatabase();
        clock.set(FeatureFlagsItConfig.NOW);
        FeatureFlagsItConfig.resetCatalog(jdbc);
        it.removeFirm(FeatureFlagsItConfig.PLATFORM_FIRM);
        it.rawFirm(FeatureFlagsItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(FeatureFlagsItConfig.PLATFORM_FIRM, FeatureFlagsItConfig.OWNER, "ADMIN", null);
        it.user(FeatureFlagsItConfig.PLATFORM_FIRM, FeatureFlagsItConfig.ADMIN, "ADMIN", null);
        it.user(FeatureFlagsItConfig.PLATFORM_FIRM, "employee", "EMPLOYEE", null);
        firmA = it.firm("Contábil Exemplo A", "ACTIVE");
        firmB = it.firm("Contábil Exemplo B", "BLOCKED");
        it.user(firmA, "admina", "ADMIN", null);
        owner = it.token(FeatureFlagsItConfig.OWNER);
        admin = it.token(FeatureFlagsItConfig.ADMIN);
        csHubEmployee = it.token("employee");
        firmAdminA = it.token("admina");
        flagsProperties.setEnabled(true);
        featureService.refresh();
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(logs);
        flagsProperties.setEnabled(false);
        simulationProperties.setEnabled(false);
        FeatureFlagsItConfig.resetCatalog(jdbc);
        it.removeAll();
        it.removeFirm(FeatureFlagsItConfig.PLATFORM_FIRM);
    }

    // ------------------------------------------------------------------ readings and access

    @Test
    void theListBringsTheCatalogWithTheViewerAndTheModule() throws Exception {
        JsonNode page = it.ok(get(FEATURES), admin);
        assertThat(page.get("moduleEnabled").asBoolean()).isTrue();
        assertThat(page.get("viewer").get("platformOwner").asBoolean()).isFalse();
        assertThat(page.get("totalElements").asLong()).isEqualTo(8);
        assertThat(page.get("size").asInt()).isEqualTo(50);
        // order: application, stage (DEVELOPMENT before GENERAL), key
        assertThat(keys(page)).containsExactly(FeatureKeys.STATE_PORTAL_COLLECTOR, FeatureKeys.STATE_PORTAL_IMPORT,
                FeatureKeys.MONTH_CLOSING_BOARD, FeatureKeys.MANUAL_RECTIFICATION, FeatureKeys.IBS_CBS_CALCULATOR,
                FeatureKeys.STOCK_CREDIT, FeatureKeys.MENU_CTE, FeatureKeys.MENU_NFCE);
        JsonNode calc = page.get("content").get(4);
        assertThat(calc.get("name").asText()).isEqualTo("Calculadora de IBS/CBS");
        assertThat(calc.get("stage").asText()).isEqualTo("DEVELOPMENT");
        assertThat(calc.get("requiresOwner").asBoolean()).isTrue();
        assertThat(calc.get("ceiling").get("variable").asText()).isEqualTo("TAXIFY_IBSCBS_SIMULATION_ENABLED");
        assertThat(calc.get("ceiling").get("enabled").asBoolean()).isFalse();
        assertThat(calc.get("failValue").asBoolean()).isFalse();
        assertThat(calc.get("inCode").asBoolean()).isTrue();
        assertThat(calc.get("firmCount").asInt()).isZero();
        assertThat(calc.get("effectiveSummary").asText()).isEqualTo("OFF_BY_CEILING");
        assertThat(calc.get("version").asLong()).isZero();
        assertThat(calc.get("updatedBy").asText()).isEqualTo("system");
        JsonNode cte = page.get("content").get(6);
        assertThat(cte.get("ceiling").isNull()).isTrue();
        assertThat(cte.get("failValue").asBoolean()).isTrue();
        assertThat(cte.get("effectiveSummary").asText()).isEqualTo("ALL");

        assertThat(it.ok(get(FEATURES), owner).get("viewer").get("platformOwner").asBoolean()).isTrue();
        assertThat(keys(it.ok(get(FEATURES).param("q", "CT-E"), admin))).containsExactly(FeatureKeys.MENU_CTE);
        assertThat(keys(it.ok(get(FEATURES).param("q", "nfce"), admin))).containsExactly(FeatureKeys.MENU_NFCE);
        assertThat(keys(it.ok(get(FEATURES).param("stage", "development"), admin)))
                .containsExactly(FeatureKeys.STATE_PORTAL_COLLECTOR, FeatureKeys.STATE_PORTAL_IMPORT, FeatureKeys.MONTH_CLOSING_BOARD, FeatureKeys.MANUAL_RECTIFICATION,
                        FeatureKeys.IBS_CBS_CALCULATOR, FeatureKeys.STOCK_CREDIT);
        assertThat(keys(it.ok(get(FEATURES).param("application", "portal"), admin))).isEmpty();
        JsonNode second = it.ok(get(FEATURES).param("size", "5").param("page", "1"), admin);
        assertThat(keys(second)).containsExactly(FeatureKeys.STOCK_CREDIT, FeatureKeys.MENU_CTE, FeatureKeys.MENU_NFCE);
        assertThat(second.get("totalPages").asInt()).isEqualTo(2);
        assertThat(second.get("last").asBoolean()).isTrue();
        expectError(get(FEATURES).param("stage", "LAUNCHED"), admin, 400, "error.feature.flag.stage.invalid");

        // CA-03: GENERAL with the ceiling off
        jdbc.update("UPDATE feature_flags SET stage = 'GENERAL' WHERE flag_key = ?", FeatureKeys.IBS_CBS_CALCULATOR);
        assertThat(it.ok(get(CALC), admin).get("effectiveSummary").asText()).isEqualTo("OFF_BY_CEILING");
        simulationProperties.setEnabled(true);
        assertThat(it.ok(get(CALC), admin).get("effectiveSummary").asText()).isEqualTo("ALL");
    }

    /** CA-13, Q-ROM-04: a firm's ADMIN and a CS Hub user outside the list get the answer of every /platform route. */
    @Test
    void onlyThePlatformAdminReachesTheConsole() throws Exception {
        for (String token : List.of(firmAdminA, csHubEmployee)) {
            assertThat(status(it.call(get(FEATURES), token))).isEqualTo(403);
            assertThat(status(it.call(get(BASE + "/platform/plans"), token))).isEqualTo(403);
            assertThat(status(it.call(get(CALC + "/events"), token))).isEqualTo(403);
            assertThat(status(it.call(stage(CALC, "PILOT", REASON, 0), token))).isEqualTo(403);
        }
        expectError(get(FEATURES + "/taxify.menu.unknown"), admin, 404, "error.feature.flag.not.found");
        expectError(stage(FEATURES + "/taxify.menu.unknown", "PILOT", REASON, 0), admin, 404, "error.feature.flag.not.found");
    }

    /** Section 6.2: with the module off the reads work and every change is 409. */
    @Test
    void withTheModuleOffTheConsoleIsReadOnly() throws Exception {
        flagsProperties.setEnabled(false);
        JsonNode page = it.ok(get(FEATURES), admin);
        assertThat(page.get("moduleEnabled").asBoolean()).isFalse();
        assertThat(page.get("content").get(0).get("effectiveSummary").asText()).isEqualTo("OFF_BY_MODULE");
        expectError(stage(CTE, "PILOT", REASON, 0), owner, 409, "error.feature.module.disabled");
        expectError(killSwitch(CTE, true, REASON, 0), owner, 409, "error.feature.module.disabled");
        expectError(firms(CTE, List.of(firmA), REASON, 0), owner, 409, "error.feature.module.disabled");
        assertThat(nonSeededEvents()).isZero();
    }

    // ------------------------------------------------------------------ the owner (CT-11 to CT-13)

    /** CT-11 (with P-ROM-02 b), CA-04, CA-05. */
    @Test
    void theNonOwnerAdminCannotTouchGeneralNorReleaseASensitiveKillSwitch() throws Exception {
        long revision = revision();
        tick();
        JsonNode pilot = it.ok(stage(CALC, "PILOT", REASON, 0), admin);
        assertThat(pilot.get("stage").asText()).isEqualTo("PILOT");
        assertThat(pilot.get("version").asLong()).isEqualTo(1);
        assertThat(pilot.get("viewer").get("platformOwner").asBoolean()).isFalse();
        assertThat(pilot.get("moduleEnabled").asBoolean()).isTrue();
        assertThat(it.ok(get(CALC), owner).get("viewer").get("platformOwner").asBoolean()).isTrue();

        MvcResult toGeneral = expectError(stage(CALC, "GENERAL", REASON, 1), admin, 403, "error.feature.flag.owner.required");
        assertThat(it.body(toGeneral).get("action").asText()).isEqualTo("STAGE_GENERAL");
        assertThat(it.body(toGeneral).get("message").asText()).isEqualTo("Só o dono da plataforma pode fazer esta mudança.");
        assertThat(messages()).anyMatch(m -> m.startsWith("feature.owner.denied key=" + FeatureKeys.IBS_CBS_CALCULATOR
                + " action=STAGE_GENERAL actorUserId="));

        // GENERAL → PILOT of a menu (no "exige Tony"): still the owner's
        MvcResult fromGeneral = expectError(stage(CTE, "PILOT", REASON, 0), admin, 403, "error.feature.flag.owner.required");
        assertThat(it.body(fromGeneral).get("action").asText()).isEqualTo("STAGE_GENERAL");

        // the calculator's kill switch: the admin turns it on, only the owner releases it
        tick();
        assertThat(it.ok(killSwitch(CALC, true, REASON, 1), admin).get("killSwitch").asBoolean()).isTrue();
        MvcResult release = expectError(killSwitch(CALC, false, REASON, 2), admin, 403, "error.feature.flag.owner.required");
        assertThat(it.body(release).get("action").asText()).isEqualTo("KILL_SWITCH");
        tick();
        assertThat(it.ok(killSwitch(CALC, false, REASON, 2), owner).get("killSwitch").asBoolean()).isFalse();

        // CA-05: the CT-e menu's kill switch, both ways, by the admin
        tick();
        assertThat(it.ok(killSwitch(CTE, true, REASON, 0), admin).get("effectiveSummary").asText()).isEqualTo("OFF_BY_KILL_SWITCH");
        tick();
        assertThat(it.ok(killSwitch(CTE, false, REASON, 1), admin).get("killSwitch").asBoolean()).isFalse();

        // the owner moves into and out of GENERAL
        tick();
        assertThat(it.ok(stage(CALC, "GENERAL", REASON, 3), owner).get("stage").asText()).isEqualTo("GENERAL");
        tick();
        assertThat(it.ok(stage(CALC, "DEVELOPMENT", REASON, 4), owner).get("stage").asText()).isEqualTo("DEVELOPMENT");

        JsonNode eventsPage = it.ok(get(CALC + "/events").param("size", "4"), admin);
        assertThat(eventsPage.get("number").asInt()).isZero();
        assertThat(eventsPage.get("totalPages").asInt()).isEqualTo(2);
        assertThat(eventsPage.get("last").asBoolean()).isFalse();
        JsonNode events = it.ok(get(CALC + "/events"), admin).get("content");
        assertThat(events).extracting(e -> e.get("type").asText()).containsExactly("STAGE_CHANGED", "STAGE_CHANGED",
                "KILL_SWITCH_OFF", "KILL_SWITCH_ON", "STAGE_CHANGED", "SEEDED");
        assertThat(events.get(2).get("actorOwner").asBoolean()).isTrue();
        assertThat(events.get(3).get("actorOwner").asBoolean()).isFalse();
        assertThat(events.get(3).get("actorLogin").asText()).isEqualTo(FeatureFlagsItConfig.ADMIN);
        assertThat(revision()).isEqualTo(revision + 7);
        assertThat(messages()).anyMatch(m -> m.matches("feature\\.flag\\.changed key=" + FeatureKeys.MENU_CTE.replace(".", "\\.")
                + " type=KILL_SWITCH_ON actorUserId=[0-9a-f-]{36} owner=false revision=\\d+"));
    }

    // ------------------------------------------------------------------ history, no-op, concurrency

    /** CA-10, CT-16, CT-22: the event with before, after, reason, author and the Recife date; a no-op writes nothing. */
    @Test
    void everyChangeHasItsEventAndANoOpHasNone() throws Exception {
        clock.set(LocalDateTime.of(2026, 12, 31, 23, 59, 59));
        MvcResult shortReason = expectError(stage(CALC, "PILOT", "curto", 0), admin, 400, "error.feature.flag.reason.required");
        assertThat(it.body(shortReason).get("min").asInt()).isEqualTo(10);
        assertThat(it.body(shortReason).get("max").asInt()).isEqualTo(500);
        expectError(stage(CALC, "PILOT", "x".repeat(501), 0), admin, 400, "error.feature.flag.reason.required");
        expectError(stage(CALC, "LAUNCHED", REASON, 0), admin, 400, "error.feature.flag.stage.invalid");
        expectError(put(CALC + "/kill-switch").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + REASON + "\",\"version\":0}"), admin, 400, "error.generic.bad.request");

        it.ok(stage(CALC, "PILOT", "  " + REASON + "  ", 0), admin);
        JsonNode event = it.ok(get(CALC + "/events"), admin).get("content").get(0);
        assertThat(event.get("type").asText()).isEqualTo("STAGE_CHANGED");
        assertThat(event.get("before").get("stage").asText()).isEqualTo("DEVELOPMENT");
        assertThat(event.get("after").get("stage").asText()).isEqualTo("PILOT");
        assertThat(event.get("reason").asText()).isEqualTo(REASON);
        assertThat(event.get("actorLogin").asText()).isEqualTo(FeatureFlagsItConfig.ADMIN);
        assertThat(event.get("createdAt").asText()).isEqualTo("2026-12-31T23:59:59-03:00");
        JsonNode detail = it.ok(get(CALC), admin);
        assertThat(detail.get("updatedAt").asText()).isEqualTo("2026-12-31T23:59:59-03:00");
        assertThat(detail.get("updatedBy").asText()).isEqualTo(FeatureFlagsItConfig.ADMIN);

        long revision = revision();
        long events = nonSeededEvents();
        JsonNode same = it.ok(stage(CALC, "PILOT", REASON, 1), admin);
        assertThat(same.get("version").asLong()).isEqualTo(1);
        it.ok(killSwitch(CALC, false, REASON, 1), admin);
        it.ok(firms(CALC, List.of(), REASON, 1), admin);
        assertThat(revision()).isEqualTo(revision);
        assertThat(nonSeededEvents()).isEqualTo(events);
    }

    /** CA-07, CT-15: two writes with the same version at once - one 200 (version 1), one 409 with currentVersion 1. */
    @Test
    void twoWritesWithTheSameVersionOneWins() throws Exception {
        long revision = revision();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<MvcResult>> calls = List.of(
                    () -> {
                        start.await();
                        return it.call(stage(CALC, "PILOT", REASON, 0), admin);
                    },
                    () -> {
                        start.await();
                        return it.call(stage(CALC, "BETA", REASON, 0), owner);
                    });
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Callable<MvcResult> call : calls) {
                futures.add(pool.submit(call));
            }
            start.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get());
            }
            assertThat(results).extracting(ReformItSupport::status).containsExactlyInAnyOrder(200, 409);
            MvcResult conflict = results.stream().filter(r -> status(r) == 409).findFirst().orElseThrow();
            assertThat(it.code(conflict)).isEqualTo("error.feature.flag.concurrent.update");
            assertThat(it.body(conflict).get("currentVersion").asLong()).isEqualTo(1);
            assertThat(it.body(conflict).get("message").asText()).startsWith("Outra pessoa alterou");
        } finally {
            pool.shutdownNow();
        }
        assertThat(revision()).isEqualTo(revision + 1);
        assertThat(it.ok(get(CALC), admin).get("version").asLong()).isEqualTo(1);
        expectError(stage(CALC, "INTERNAL", REASON, 0), admin, 409, "error.feature.flag.concurrent.update");
        expectError(put(CALC + "/stage").contentType(MediaType.APPLICATION_JSON)
                .content("{\"stage\":\"INTERNAL\",\"reason\":\"" + REASON + "\"}"), admin, 409, "error.feature.flag.concurrent.update");
    }

    // ------------------------------------------------------------------ the firm list (ROM-RN-13)

    /** CA-12, CT-17, CT-18: limit, unknown and deleted firms; the detail by name; the event with the ids in and out. */
    @Test
    void theFirmListIsCheckedAndTheEventKeepsTheIds() throws Exception {
        List<UUID> tooMany = IntStream.range(0, 501).mapToObj(i -> UUID.randomUUID()).toList();
        MvcResult limit = expectError(firms(CALC, tooMany.stream().map(UUID::toString).toList(), REASON, 0), admin, 400,
                "error.feature.flag.firms.limit");
        assertThat(it.body(limit).get("max").asInt()).isEqualTo(500);

        String deleted = it.firm("Contábil Excluído", "ACTIVE");
        jdbc.update("UPDATE accounting_firms SET deleted = 1 WHERE id = ?", deleted);
        String unknown = UUID.randomUUID().toString();
        MvcResult invalid = expectError(firms(CALC, List.of(firmA, unknown, deleted), REASON, 0), admin, 400,
                "error.feature.flag.firms.invalid");
        assertThat(it.body(invalid).get("invalidFirmIds")).extracting(JsonNode::asText).containsExactly(unknown, deleted);
        assertThat(it.body(invalid).has("details") && it.body(invalid).get("details").has("invalidFirmIds")).isFalse();

        JsonNode detail = it.ok(firms(CALC, List.of(firmB, firmA, firmA), REASON, 0), admin);
        assertThat(detail.get("firmCount").asInt()).isEqualTo(2);
        assertThat(detail.get("firms")).extracting(f -> f.get("firmId").asText()).containsExactly(firmA, firmB);
        assertThat(detail.get("firms").get(0).get("status").asText()).isEqualTo("ACTIVE");
        assertThat(detail.get("firms").get(1).get("status").asText()).isEqualTo("BLOCKED");
        assertThat(detail.get("firms").get(0).get("addedBy").asText()).isEqualTo(FeatureFlagsItConfig.ADMIN);
        assertThat(detail.get("firms").get(0).get("addedAt").asText()).isEqualTo("2026-12-01T09:00:00-03:00");

        clock.set(FeatureFlagsItConfig.NOW.plusHours(1));
        JsonNode changed = it.ok(firms(CALC, List.of(firmA), REASON, 1), owner);
        assertThat(changed.get("firms")).extracting(f -> f.get("firmId").asText()).containsExactly(firmA);
        assertThat(changed.get("firms").get(0).get("addedAt").asText()).as("a firm that stays keeps its date")
                .isEqualTo("2026-12-01T09:00:00-03:00");
        JsonNode event = it.ok(get(CALC + "/events"), admin).get("content").get(0);
        assertThat(event.get("type").asText()).isEqualTo("FIRMS_CHANGED");
        assertThat(event.get("before").get("firmCount").asInt()).isEqualTo(2);
        assertThat(event.get("after").get("added")).isEmpty();
        assertThat(event.get("after").get("removed")).extracting(JsonNode::asText).containsExactly(firmB);
        assertThat(event.toString()).doesNotContain("Contábil");

        // ROM-RN-09: a firm deleted afterwards leaves the list and the counts
        jdbc.update("UPDATE accounting_firms SET deleted = 1 WHERE id = ?", firmA);
        assertThat(it.ok(get(CALC), admin).get("firms")).isEmpty();
        assertThat(it.ok(get(FEATURES), admin).get("content").get(0).get("firmCount").asInt()).isZero();
        jdbc.update("UPDATE accounting_firms SET deleted = 0 WHERE id = ?", firmA);
    }

    // ------------------------------------------------------------------ helpers

    private LocalDateTime now = FeatureFlagsItConfig.NOW;

    /** One second later: the events of one test never share a microsecond (the history is ordered by date). */
    private void tick() {
        now = now.plusSeconds(1);
        clock.set(now);
    }

    private MvcResult expectError(MockHttpServletRequestBuilder request,
                                  String token, int status, String code) throws Exception {
        MvcResult result = it.call(request, token);
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(status);
        assertThat(it.code(result)).isEqualTo(code);
        return result;
    }

    private MockHttpServletRequestBuilder stage(String url, String stage,
                                                                                             String reason, long version) {
        return put(url + "/stage").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("stage", stage, "reason", reason, "version", version)));
    }

    private MockHttpServletRequestBuilder killSwitch(String url, boolean active,
                                                                                                  String reason, long version) {
        return put(url + "/kill-switch").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("active", active, "reason", reason, "version", version)));
    }

    private MockHttpServletRequestBuilder firms(String url, List<String> ids,
                                                                                             String reason, long version) {
        return put(url + "/firms").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("firmIds", ids, "reason", reason, "version", version)));
    }

    private static List<String> keys(JsonNode page) {
        List<String> keys = new ArrayList<>();
        page.get("content").forEach(item -> keys.add(item.get("key").asText()));
        return keys;
    }

    private long revision() {
        return jdbc.queryForObject("SELECT revision FROM feature_flag_revision WHERE id = 1", Long.class);
    }

    private long nonSeededEvents() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM feature_flag_events WHERE event_type <> 'SEEDED'", Long.class);
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
    }
}
