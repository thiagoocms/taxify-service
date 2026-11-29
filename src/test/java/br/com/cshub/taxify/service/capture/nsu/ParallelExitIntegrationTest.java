package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * N2-RN-01 a 03 on the local MySQL (CT-N2-01 to 06): the parallel past its target date stays PARALLEL and overdue, the
 * exit by CRITERIA_MET without the criterion is a 409 with the streak, OVERRIDE with a reason of the list turns the firm
 * into NSU, approving twice is idempotent (also two at the same time: one writes, both answer the same approvedAt), the
 * PUT back to the parallel or to PERIOD clears the approval and parallel=false records a DIRECT one. Fictitious firm.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-",
        // N2-RN-17: the NSU is only turned on for a new firm with CERT_ENCRYPTION_KEY (fictitious here)
        "taxify.secrets.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=", "taxify.integration-key.backfill-on-startup=false"})
class ParallelExitIntegrationTest {

    @Autowired
    private NsuPanelService service;
    @Autowired
    private NsuModeService modeService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private Clock clock;

    private String firm;

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        firm = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', ?)", firm,
                Timestamp.valueOf(LocalDateTime.now(clock)), "Escritorio Paralelo " + firm.substring(0, 8));
        // N2-RN-18: the NSU only goes on with a SIEG key (fictitious, one per firm)
        jdbc.update("INSERT INTO firm_integrations (id, accounting_firm_id, type, api_key, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'SIEG', ?, 0, NOW(), 'it')", UUID.randomUUID().toString(), firm, "chave-ficticia-" + firm);
    }

    @AfterEach
    void tearDown() {
        if (firm != null) {
            jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        }
    }

    private UUID firmId() {
        return UUID.fromString(firm);
    }

    private NsuDTOs.CaptureProvider put(String mode, LocalDate parallelUntil, Boolean parallel) {
        return service.configure(firmId(), new NsuDTOs.CaptureProviderRequest(null, mode, parallelUntil, parallel), "it");
    }

    private NsuDTOs.CaptureProvider exit(String kind, String reason) {
        return service.exitParallel(firmId(), new NsuDTOs.ParallelExitRequest(kind, reason), "tony.plataforma");
    }

    private void targetDate(LocalDate date) {
        jdbc.update("UPDATE firm_capture_providers SET parallel_until = ? WHERE accounting_firm_id = ?", date, firm);
    }

    @Test
    void ctN201PastTheTargetDateTheFirmStaysInTheParallelAndOverdue() {
        put("NSU", null, null);
        targetDate(LocalDate.now(clock).minusDays(1));
        NsuDTOs.CaptureProvider provider = service.providerOf(firmId());
        assertThat(provider.effectiveMode()).isEqualTo("PARALLEL");
        assertThat(provider.overdue()).isTrue();
        assertThat(provider.parallelExit()).isNull();
        assertThat(modeService.firmsReplacingPeriod()).doesNotContain(firmId());

        JsonNode body = json.valueToTree(provider);
        assertThat(body.get("overdue").asBoolean()).isTrue();
        assertThat(body.has("parallelExit")).isTrue();
        assertThat(body.get("ready").asBoolean()).isFalse();
        assertThat(body.get("streakDays").asInt()).isZero();
        assertThat(body.get("requiredDays").asInt()).isEqualTo(30);
    }

    @Test
    void ctN203CriteriaMetWithoutTheCriterionIsA409WithTheStreak() {
        put("NSU", null, null);
        assertThatThrownBy(() -> exit("CRITERIA_MET", null)).isInstanceOfSatisfying(ConflictException.class, error -> {
            assertThat(error.getCode()).isEqualTo("error.capture.nsu.parallel.not.ready");
            assertThat(error.getExtras()).containsEntry("streakDays", 0).containsEntry("requiredDays", 30)
                    .containsEntry("failingChecks", List.of());
        });
        assertThat(service.providerOf(firmId()).effectiveMode()).isEqualTo("PARALLEL");
    }

    @Test
    void ctN204OverrideWithAReasonOfTheListEndsTheParallelAndApprovingAgainIsIdempotent() {
        put("NSU", null, null);
        NsuDTOs.CaptureProvider approved = exit("OVERRIDE", "EXPLAINED_NEW_COMPANY");
        assertThat(approved.effectiveMode()).isEqualTo("NSU");
        assertThat(approved.overdue()).isFalse();
        assertThat(approved.parallelExit().kind()).isEqualTo("OVERRIDE");
        assertThat(approved.parallelExit().reason()).isEqualTo("EXPLAINED_NEW_COMPANY");
        assertThat(approved.parallelExit().approvedBy()).isEqualTo("tony.plataforma");
        assertThat(approved.parallelExit().approvedAt()).isNotNull();
        assertThat(modeService.firmsReplacingPeriod()).as("the period mode only serves the queue of F1").contains(firmId());
        String snapshot = jdbc.queryForObject("SELECT parallel_exit_snapshot FROM firm_capture_providers WHERE accounting_firm_id = ?",
                String.class, firm);
        assertThat(json.readTree(snapshot).get("requiredDays").asInt()).isEqualTo(30);

        NsuDTOs.CaptureProvider again = exit("CRITERIA_MET", null);
        assertThat(again.parallelExit()).isEqualTo(approved.parallelExit());
    }

    @Test
    void ctN206TwoApprovalsAtTheSameTimeWriteOnceAndAnswerTheSameState() throws Exception {
        put("NSU", null, null);
        CountDownLatch start = new CountDownLatch(1);
        Callable<NsuDTOs.CaptureProvider> approve = () -> {
            start.await();
            return exit("OVERRIDE", "OTHER");
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<NsuDTOs.CaptureProvider> a = pool.submit(approve);
            Future<NsuDTOs.CaptureProvider> b = pool.submit(approve);
            start.countDown();
            NsuDTOs.CaptureProvider first = a.get();
            NsuDTOs.CaptureProvider second = b.get();
            assertThat(first.effectiveMode()).isEqualTo("NSU");
            assertThat(second.parallelExit()).isEqualTo(first.parallelExit());
        } finally {
            pool.shutdownNow();
        }
        Map<String, Object> stored = jdbc.queryForMap("SELECT version, parallel_exit_kind FROM firm_capture_providers"
                + " WHERE accounting_firm_id = ?", firm);
        assertThat(stored.get("parallel_exit_kind")).isEqualTo("OVERRIDE");
        assertThat(((Number) stored.get("version")).longValue()).as("one upsert + one approval").isEqualTo(1L);
    }

    @Test
    void outOfTheParallelTheExitIsA409WithTheMode() {
        assertThatThrownBy(() -> exit("OVERRIDE", "OTHER")).isInstanceOfSatisfying(ConflictException.class, error -> {
            assertThat(error.getCode()).isEqualTo("error.capture.nsu.parallel.not.active");
            assertThat(error.getExtras()).containsEntry("effectiveMode", "PERIOD");
        });
        assertThatThrownBy(() -> service.exitParallel(UUID.randomUUID(), new NsuDTOs.ParallelExitRequest("OVERRIDE", "OTHER"), "it"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void caN203ThePutBackToTheParallelClearsTheApprovalAndRestartsTheStreak() {
        LocalDate today = LocalDate.now(clock);
        put("NSU", null, null);
        exit("OVERRIDE", "OTHER");
        assertThat(put("NSU", null, null).effectiveMode()).as("a re-save without a date keeps the approval").isEqualTo("NSU");

        NsuDTOs.CaptureProvider back = put("NSU", today.plusDays(15), null);
        assertThat(back.effectiveMode()).isEqualTo("PARALLEL");
        assertThat(back.parallelExit()).isNull();
        assertThat(back.parallelUntil()).isEqualTo(today.plusDays(15));
        assertThat(jdbc.queryForObject("SELECT parallel_streak_from FROM firm_capture_providers WHERE accounting_firm_id = ?",
                LocalDate.class, firm)).isEqualTo(today);
    }

    @Test
    void periodClearsTheApprovalAndParallelFalseRecordsADirectOne() {
        NsuDTOs.CaptureProvider direct = put("NSU", null, false);
        assertThat(direct.effectiveMode()).isEqualTo("NSU");
        assertThat(direct.parallelExit().kind()).isEqualTo("DIRECT");
        assertThat(direct.parallelExit().reason()).isNull();

        NsuDTOs.CaptureProvider period = put("PERIOD", null, null);
        assertThat(period.effectiveMode()).isEqualTo("PERIOD");
        assertThat(period.parallelExit()).isNull();

        NsuDTOs.CaptureProvider again = put("NSU", null, null);
        assertThat(again.effectiveMode()).as("turned on again: a new parallel").isEqualTo("PARALLEL");
        assertThat(again.parallelExit()).isNull();
    }
}
