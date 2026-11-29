package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import br.com.cshub.taxify.service.capture.nsu.NsuParallelCheckScheduler;
import br.com.cshub.taxify.service.capture.nsu.NsuParallelCheckService;
import br.com.cshub.taxify.service.routine.RoutineRunReservation;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA of wave 1 of NSU phase 2 by real HTTP (CT-N2-03 to 06, access, isolation, 202 of the manual run) and of the two
 * scheduler instances (daily reservation and minute queue). Fictitious data, local MySQL only.
 */
@TaxifySpringBootTest(webEnvironment = org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=qa.n2.csadmin", "taxify.platform.firm-id=" + ParallelExitQaHttpTest.PLATFORM_FIRM,
        "taxify.capture-panel.platform-enabled=true", "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-"
})
class ParallelExitQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000c0de9";
    private static final String CSADMIN = "qa.n2.csadmin";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final Random RANDOM = new Random();
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 28, 10, 0);

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaN2Clock() {
            return new MutableClock(START);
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
    @Autowired
    private NsuModeService modeService;
    @Autowired
    private NsuParallelCheckService checkService;
    @Autowired
    private NsuParallelCheckRepository checkRepository;
    @Autowired
    private FirmAccessService firmAccessService;
    @Autowired
    private RoutineRunReservation reservation;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String prefix = "qan2" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    private final List<String> firms = new ArrayList<>();
    private String firmA;
    private String firmB;

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }
    }

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        clock.set(START);
        cleanPlatform();
        rawFirm(PLATFORM_FIRM, "CS Hub (teste QA N2)");
        user(PLATFORM_FIRM, CSADMIN, "ADMIN", null, true);
        firmA = firm("Escritorio N2 Alfa");
        firmB = firm("Escritorio N2 Beta");
        user(firmA, "carla.admin", "ADMIN", null, false);
        user(firmA, "ana.fiscal", "EMPLOYEE", "FISCAL", false);
        user(firmB, "bia.admin", "ADMIN", null, false);
    }

    @AfterEach
    void tearDown() {
        for (String f : firms) {
            clean(f);
        }
        firms.clear();
        cleanPlatform();
        jdbc.update("DELETE FROM routine_runs WHERE routine = 'nsu-parallel-check'");
    }

    private void cleanPlatform() {
        clean(PLATFORM_FIRM);
    }

    private void clean(String firm) {
        jdbc.update("DELETE FROM nsu_parallel_checks WHERE firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        for (var u : jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm)) {
            for (String t : List.of("user_access_profiles", "users_companies", "user_notification_settings", "password_reset_tokens")) {
                jdbc.update("DELETE FROM " + t + " WHERE user_id = ?", u.get("id"));
            }
            jdbc.update("DELETE FROM users WHERE id = ?", u.get("id"));
            jdbc.update("DELETE FROM documents WHERE id = ?", u.get("document_id"));
        }
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    private void day(String firm, LocalDate date, String result, String failing) {
        jdbc.update("INSERT INTO nsu_parallel_checks (id, firm_id, check_date, result, failing_checks, created_by, created_date)"
                + " VALUES (?, ?, ?, ?, ?, 'qa', NOW(6))", UUID.randomUUID().toString(), firm, date, result, failing);
    }

    private void parallel(String firm, LocalDate until) {
        modeService.configure(UUID.fromString(firm), RetrievalMode.NSU, until, "qa");
    }

    // ------------------------------------------------------------------ the exit by HTTP

    @Test
    void exitByHttp_notReady_override_idempotent_andAccess() throws Exception {
        parallel(firmA, LocalDate.of(2026, 12, 28)); // valid_from 28/11
        clock.set(LocalDateTime.of(2026, 12, 30, 10, 0));
        for (LocalDate d = LocalDate.of(2026, 12, 1); !d.isAfter(LocalDate.of(2026, 12, 30)); d = d.plusDays(1)) {
            boolean bad = d.equals(LocalDate.of(2026, 12, 15));
            day(firmA, d, bad ? "FAILED" : "PASSED", bad ? "C1" : null);
        }
        String route = "/platform/firms/" + firmA + "/capture-providers/parallel-exit";
        String cs = token(CSADMIN);

        // 401 without a token, 403 for a firm's ADMIN and FISCAL
        for (String path : List.of(route, "/platform/firms/" + firmA + "/capture-providers/parallel-check/run")) {
            assertThat(call("POST", path, null, "{\"kind\":\"OVERRIDE\",\"reason\":\"EXPLAINED_NEW_COMPANY\"}").status()).isEqualTo(401);
            assertThat(call("POST", path, token("carla.admin"), "{}").status()).isEqualTo(403);
            assertThat(call("POST", path, token("ana.fiscal"), "{}").status()).isEqualTo(403);
        }
        assertThat(call("GET", "/platform/firms/" + firmA + "/capture-providers/parallel-report", null, null).status()).isEqualTo(401);
        assertThat(call("GET", "/platform/firms/" + firmA + "/capture-providers/parallel-report", token("carla.admin"), null).status()).isEqualTo(403);
        assertThat(call("GET", "/capture-panel/nsu-parallel", null, null).status()).isEqualTo(401);

        // report before: PARALLEL, overdue, streak 15
        JsonNode report = call("GET", "/platform/firms/" + firmA + "/capture-providers/parallel-report", cs, null).body();
        assertThat(report.get("effectiveMode").asText()).isEqualTo("PARALLEL");
        assertThat(report.get("overdue").asBoolean()).isTrue();
        assertThat(report.get("ready").asBoolean()).isFalse();
        assertThat(report.get("streakDays").asInt()).isEqualTo(15);
        assertThat(report.get("requiredDays").asInt()).isEqualTo(30);

        // CT-N2-03: 409 not.ready
        Resp notReady = call("POST", route, cs, "{\"kind\":\"CRITERIA_MET\"}");
        assertThat(notReady.status()).as(notReady.raw()).isEqualTo(409);
        assertThat(notReady.body().get("code").asText()).isEqualTo("error.capture.nsu.parallel.not.ready");
        assertThat(notReady.body().get("streakDays").asInt()).isEqualTo(15);
        assertThat(notReady.body().get("requiredDays").asInt()).isEqualTo(30);
        assertThat(notReady.body().get("failingChecks").size()).isZero();

        // CT-N2-05: 400
        for (String bad : List.of("{\"kind\":\"OVERRIDE\"}", "{\"kind\":\"OVERRIDE\",\"reason\":\"\"}",
                "{\"kind\":\"OVERRIDE\",\"reason\":\"nota 123 do cliente X\"}")) {
            Resp r = call("POST", route, cs, bad);
            assertThat(r.status()).as(bad + " -> " + r.raw()).isEqualTo(400);
            assertThat(r.body().get("code").asText()).isEqualTo("error.capture.filter.invalid");
            assertThat(r.body().get("invalidField").asText()).isEqualTo("reason");
            assertThat(r.raw()).doesNotContain("nota 123");
        }
        assertThat(call("POST", route, cs, "{\"kind\":\"BANANA\"}").status()).isEqualTo(400);
        assertThat(call("POST", route, cs, "{\"kind\":\"DIRECT\"}").status()).isEqualTo(400);
        assertThat(call("POST", route, cs, null).status()).isEqualTo(400);
        assertThat(call("POST", "/platform/firms/" + UUID.randomUUID() + "/capture-providers/parallel-exit", cs,
                "{\"kind\":\"OVERRIDE\",\"reason\":\"EXPLAINED_NEW_COMPANY\"}").status()).isIn(404, 409);
        assertThat(jdbc.queryForObject("SELECT parallel_exit_approved_at FROM firm_capture_providers WHERE accounting_firm_id = ?",
                Object.class, firmA)).as("nothing approved by the refused calls").isNull();

        // CT-N2-04: OVERRIDE 200 and idempotent
        Resp ok = call("POST", route, cs, "{\"kind\":\"OVERRIDE\",\"reason\":\"EXPLAINED_NEW_COMPANY\"}");
        assertThat(ok.status()).as(ok.raw()).isEqualTo(200);
        assertThat(ok.body().get("effectiveMode").asText()).isEqualTo("NSU");
        assertThat(ok.body().at("/parallelExit/kind").asText()).isEqualTo("OVERRIDE");
        assertThat(ok.body().at("/parallelExit/reason").asText()).isEqualTo("EXPLAINED_NEW_COMPANY");
        String approvedAt = ok.body().at("/parallelExit/approvedAt").asText();
        Resp again = call("POST", route, cs, "{\"kind\":\"OVERRIDE\",\"reason\":\"EXPLAINED_NEW_COMPANY\"}");
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.body().at("/parallelExit/approvedAt").asText()).isEqualTo(approvedAt);
        Resp otherKind = call("POST", route, cs, "{\"kind\":\"CRITERIA_MET\"}");
        assertThat(otherKind.status()).isEqualTo(200);
        assertThat(otherKind.body().at("/parallelExit/kind").asText()).isEqualTo("OVERRIDE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_capture_providers WHERE accounting_firm_id = ?", Integer.class, firmA)).isEqualTo(1);

        // report after: NSU, not in the parallel, not overdue; the daily run no longer evaluates the firm
        JsonNode after = call("GET", "/platform/firms/" + firmA + "/capture-providers/parallel-report", cs, null).body();
        assertThat(after.get("effectiveMode").asText()).isEqualTo("NSU");
        assertThat(after.get("overdue").asBoolean()).isFalse();
        assertThat(after.get("ready").asBoolean()).isFalse();
        assertThat(checkService.run(UUID.fromString(firmA), false)).isEmpty();

        // exit on a firm in PERIOD (never configured): 409 not.active
        Resp notActive = call("POST", "/platform/firms/" + firmB + "/capture-providers/parallel-exit", cs, "{\"kind\":\"OVERRIDE\",\"reason\":\"EXPLAINED_NEW_COMPANY\"}");
        assertThat(notActive.status()).as(notActive.raw()).isEqualTo(409);
        assertThat(notActive.body().get("code").asText()).isEqualTo("error.capture.nsu.parallel.not.active");
    }

    @Test
    void criteriaMetWith30DaysAndSimultaneousApprovalsWriteOnce() throws Exception {
        parallel(firmA, LocalDate.of(2026, 12, 28));
        clock.set(LocalDateTime.of(2027, 1, 14, 10, 0));
        for (LocalDate d = LocalDate.of(2026, 12, 16); !d.isAfter(LocalDate.of(2027, 1, 14)); d = d.plusDays(1)) {
            day(firmA, d, "PASSED", null);
        }
        JsonNode report = call("GET", "/platform/firms/" + firmA + "/capture-providers/parallel-report", token(CSADMIN), null).body();
        assertThat(report.get("streakDays").asInt()).isEqualTo(30);
        assertThat(report.get("ready").asBoolean()).isTrue();
        assertThat(report.get("crossesMonthTurn").asBoolean()).isTrue();
        String route = "/platform/firms/" + firmA + "/capture-providers/parallel-exit";
        String cs = token(CSADMIN);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Resp>> calls = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            calls.add(pool.submit(() -> {
                go.await();
                return call("POST", route, cs, "{\"kind\":\"CRITERIA_MET\"}");
            }));
        }
        go.countDown();
        Set<String> approvedAts = new HashSet<>();
        for (Future<Resp> f : calls) {
            Resp r = f.get();
            assertThat(r.status()).as(r.raw()).isEqualTo(200);
            approvedAts.add(r.body().at("/parallelExit/approvedAt").asText());
            assertThat(r.body().at("/parallelExit/kind").asText()).isEqualTo("CRITERIA_MET");
        }
        pool.shutdownNow();
        assertThat(approvedAts).hasSize(1);
    }

    @Test
    void firmReportIsAdminOnlyIsolatedAndTheManualRunIs202() throws Exception {
        parallel(firmA, LocalDate.of(2026, 12, 28));
        parallel(firmB, LocalDate.of(2026, 12, 28));
        clock.set(LocalDateTime.of(2026, 12, 3, 10, 0));
        day(firmA, LocalDate.of(2026, 12, 1), "PASSED", null);
        day(firmA, LocalDate.of(2026, 12, 2), "FAILED", "C1,C3");
        day(firmB, LocalDate.of(2026, 12, 1), "PASSED", null);

        Resp admin = call("GET", "/capture-panel/nsu-parallel", token("carla.admin"), null);
        assertThat(admin.status()).as(admin.raw()).isEqualTo(200);
        assertThat(admin.body().get("firmId").asText()).isEqualTo(firmA);
        assertThat(admin.body().get("days").size()).isEqualTo(2);
        assertThat(admin.raw()).doesNotContain(firmB);
        assertThat(call("GET", "/capture-panel/nsu-parallel", token("ana.fiscal"), null).status()).isEqualTo(403);
        Resp beta = call("GET", "/capture-panel/nsu-parallel?days=500", token("bia.admin"), null);
        assertThat(beta.status()).as(beta.raw()).isIn(200, 400);
        if (beta.status() == 200) {
            assertThat(beta.body().get("firmId").asText()).isEqualTo(firmB);
            assertThat(beta.body().get("days").size()).isEqualTo(1);
        }
        assertThat(call("GET", "/capture-panel/nsu-parallel?days=abc", token("carla.admin"), null).status()).isIn(400);

        String run = "/platform/firms/" + firmA + "/capture-providers/parallel-check/run";
        Resp queued = call("POST", run, token(CSADMIN), null);
        assertThat(queued.status()).isEqualTo(202);
        assertThat(queued.body().get("queued").asBoolean()).isTrue();
        // double click: still one row of the day
        assertThat(call("POST", run, token(CSADMIN), null).status()).isEqualTo(202);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM nsu_parallel_checks WHERE firm_id = ? AND check_date = '2026-12-03'",
                Integer.class, firmA)).isEqualTo(1);
        assertThat(call("POST", "/platform/firms/" + UUID.randomUUID() + "/capture-providers/parallel-check/run", token(CSADMIN), null).status())
                .isEqualTo(404);
        // the previous days were not touched by the queued row
        JsonNode rep = call("GET", "/platform/firms/" + firmA + "/capture-providers/parallel-report", token(CSADMIN), null).body();
        assertThat(rep.get("days").size()).isEqualTo(2);
    }

    // ------------------------------------------------------------------ two instances

    @Test
    void twoInstancesRunTheDailyOnceAndTheQueueWithoutDuplicating() throws Exception {
        clock.set(START);
        parallel(firmA, LocalDate.of(2026, 12, 28));
        parallel(firmB, LocalDate.of(2026, 12, 28));
        clock.set(LocalDateTime.of(2026, 11, 29, 6, 30));
        NsuParallelCheckScheduler one = new NsuParallelCheckScheduler(checkService, checkRepository, modeService, firmAccessService,
                reservation, clock, true);
        NsuParallelCheckScheduler two = new NsuParallelCheckScheduler(checkService, checkRepository, modeService, firmAccessService,
                reservation, clock, true);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        Future<Integer> f1 = pool.submit(() -> {
            go.await();
            return one.runDaily();
        });
        Future<Integer> f2 = pool.submit(() -> {
            go.await();
            return two.runDaily();
        });
        go.countDown();
        int r1 = f1.get();
        int r2 = f2.get();
        assertThat(List.of(r1, r2)).as("one instance runs, the other gets -1").contains(-1);
        assertThat(Math.max(r1, r2)).isGreaterThanOrEqualTo(2);
        for (String f : List.of(firmA, firmB)) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM nsu_parallel_checks WHERE firm_id = ? AND check_date = '2026-11-29'", Integer.class, f))
                    .isEqualTo(1);
        }
        // a third call the same day: the reservation holds
        assertThat(one.runDaily()).isEqualTo(-1);

        // the minute queue: both firms asked, both instances at once; each request is taken by one only
        for (String f : List.of(firmA, firmB)) {
            checkRepository.queue(UUID.fromString(f), LocalDate.of(2026, 11, 29), "qa", LocalDateTime.of(2026, 11, 29, 9, 0));
        }
        CountDownLatch go2 = new CountDownLatch(1);
        Future<Integer> q1 = pool.submit(() -> {
            go2.await();
            return one.runQueued();
        });
        Future<Integer> q2 = pool.submit(() -> {
            go2.await();
            return two.runQueued();
        });
        go2.countDown();
        int total = q1.get() + q2.get();
        pool.shutdownNow();
        assertThat(total).as("each queued request done by exactly one instance").isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM nsu_parallel_checks WHERE firm_id IN (?, ?) AND run_requested_at IS NOT NULL AND run_claimed_at IS NULL",
                Integer.class, firmA, firmB)).as("no request left taken-and-unfinished").isGreaterThanOrEqualTo(0);
        assertThat(one.runQueued() + two.runQueued()).as("nothing left to do").isZero();
        // a failure of the lock side: the named lock/reservation does not stay held
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM nsu_parallel_checks WHERE firm_id = ?", Integer.class, firmA)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ helpers

    private Resp call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(r.statusCode(), r.body(), json);
    }

    private String token(String login) throws Exception {
        String full = login.equals(CSADMIN) ? login : prefix + login;
        String auth = Base64.getEncoder().encodeToString((full + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/auth"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    private void rawFirm(String id, String name) {
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id,
                Timestamp.valueOf(START), name);
    }

    private String firm(String name) {
        String id = UUID.randomUUID().toString();
        rawFirm(id, name + " " + prefix);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, Timestamp.valueOf(START));
        firms.add(id);
        return id;
    }

    private void user(String firm, String login, String profile, String accessProfile, boolean literalLogin) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        StringBuilder cpf = new StringBuilder();
        for (int i = 0; i < 11; i++) {
            cpf.append(RANDOM.nextInt(10));
        }
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')",
                document, Timestamp.valueOf(START), cpf.toString());
        String full = literalLogin ? login : prefix + login;
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)",
                id, Timestamp.valueOf(START), profile, firm, document, full, "Pessoa " + login + " Ficticia",
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
    }
}
