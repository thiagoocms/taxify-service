package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.enumerated.NsuHealthLevel;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-N2-08 against the local MySQL with a fake SIEG (CA-N2-19, 20; CT-N2-21, 22): the firm up to date runs first, one
 * first load per instance and tick (the other waits, {@code FIRST_LOAD_WAITING}), one held by the other instance does
 * not use the turn, the hard deadline ends a cycle, and a tick past the cron's period is logged. Fictitious firms.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "taxify.sieg-nsu.rate-limited-retries=0",
        "fiscal-xml.sync.storage-path=target/nsu-tick-xml",
        "taxify.cte.link-enabled=false", "taxify.cte.reparse-enabled=false"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class NsuTickIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 27, 10, 0);

    /** A clock that moves {@code stepMillis} at every reading (0 = still): the time a tick takes, without waiting it. */
    static class SteppingClock extends Clock {
        volatile Instant now = NOW.atZone(ZoneId.of("America/Recife")).toInstant();
        volatile long stepMillis;

        @Override
        public ZoneId getZone() {
            return ZoneId.of("America/Recife");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public synchronized Instant instant() {
            Instant current = now;
            now = now.plusMillis(stepMillis);
            return current;
        }
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        SteppingClock tickTestClock() {
            return new SteppingClock();
        }

        @Bean
        @Primary
        FakeCursorProvider tickTestProvider() {
            return new FakeCursorProvider();
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FakeCursorProvider sieg;
    @Autowired
    private NsuCaptureScheduler scheduler;
    @Autowired
    private NsuCaptureService captureService;
    @Autowired
    private NsuModeService modeService;
    @Autowired
    private NsuHealthService healthService;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @Autowired
    private SiegNsuProperties properties;
    @Autowired
    private SteppingClock clock;

    private final List<UUID> firms = new ArrayList<>();
    private UUID f1;
    private UUID f2;
    private UUID f3;

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        clock.now = NOW.atZone(ZoneId.of("America/Recife")).toInstant();
        clock.stepMillis = 0;
        sieg.reset();
        sieg.first = 563_888;
        sieg.last = 1_214_885;
        // the ticks below see only these firms (other tests' firms are cleaned by them)
        f1 = firm(1_214_765L);   // lag 120: up to date
        f2 = firm(814_885L);     // 400.000 behind
        f3 = firm(914_885L);     // 300.000 behind
    }

    @AfterEach
    void cleanUp() {
        properties.setFirstLoadsPerInstance(1);
        properties.setTickHardDeadlineSeconds(270);
        for (UUID firmId : firms) {
            String firm = firmId.toString();
            for (String stream : jdbc.queryForList("SELECT id FROM capture_stream WHERE scope_id = ?", String.class, firm)) {
                jdbc.update("DELETE FROM capture_read_failures WHERE stream_id = ?", stream);
                jdbc.update("DELETE FROM capture_stream_alerts WHERE stream_id = ?", stream);
                jdbc.update("DELETE FROM capture_stream_daily_stats WHERE stream_id = ?", stream);
            }
            jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
            jdbc.update("DELETE FROM provider_rate_slots WHERE scope_key = ?", firm);
            jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM recovery_tasks WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        }
        firms.clear();
    }

    /** A firm with the NSU on and its stream at {@code cursor} of the range 563.888..1.214.885, checked just now. */
    private UUID firm(long cursor) {
        UUID id = UUID.randomUUID();
        Timestamp created = Timestamp.valueOf(NOW.minusDays(60));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', ?)",
                id.toString(), created, "Escritorio Tick " + id.toString().substring(0, 6));
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), id.toString(), created);
        jdbc.update("INSERT INTO firm_integrations (id, accounting_firm_id, type, api_key, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'SIEG', ?, 0, NOW(), 'it')", UUID.randomUUID().toString(), id.toString(), "chave-ficticia-tick-" + id);
        firms.add(id);
        modeService.configure(id, RetrievalMode.NSU, NOW.toLocalDate().plusDays(30), "it");
        String stream = streamRepository.ensureFirmStream(id, "SIEG", RetrievalMode.NSU.name(), Instant.now()).id();
        jdbc.update("UPDATE capture_stream SET cursor_value = ?, provider_first_cursor = 563888, provider_last_cursor = 1214885,"
                        + " provider_range_checked_at = ?, first_load_done_at = NULL WHERE id = ?", cursor,
                Timestamp.valueOf(LocalDateTime.ofInstant(clock.now, ZoneOffset.UTC)), stream);
        return id;
    }

    private CaptureStreamRepository.Stream stream(UUID firmId) {
        return streamRepository.findFirmStream(firmId, "SIEG", RetrievalMode.NSU.name()).orElseThrow();
    }

    @Test
    void theFirmUpToDateRunsFirstAndOnlyOneFirstLoadGetsTheTurn() {
        scheduler.runAll();

        assertThat(stream(f1).lastAttemptAt()).as("up to date: always runs").isNotNull();
        assertThat(stream(f3).lastAttemptAt()).as("the smaller lag gets the turn").isNotNull();
        assertThat(stream(f2).lastAttemptAt()).isNull();
        assertThat(stream(f2).firstLoadWaitingAt()).isNotNull();
        assertThat(stream(f3).firstLoadWaitingAt()).isNull();
        assertThat(healthService.evaluateFirms(List.of(f2)).get(f2).health().level()).isEqualTo(NsuHealthLevel.FIRST_LOAD_WAITING);
        assertThat(healthService.evaluateFirms(List.of(f3)).get(f3).health().level()).isEqualTo(NsuHealthLevel.FIRST_LOAD);

        // with two turns per instance, F2 runs too in the next tick
        clock.now = clock.now.plusSeconds(300);
        properties.setFirstLoadsPerInstance(2);
        scheduler.runAll();
        assertThat(stream(f2).lastAttemptAt()).isNotNull();
        assertThat(stream(f2).firstLoadWaitingAt()).as("cleared by its own cycle").isNull();
    }

    @Test
    void aFirstLoadHeldByTheOtherInstanceDoesNotUseTheTurn() {
        // instance B already holds F3's stream: this instance takes F2 instead
        jdbc.update("UPDATE capture_stream SET lease_owner = 'instancia-b', lease_until = ?, last_attempt_at = ? WHERE scope_id = ?",
                Timestamp.valueOf(LocalDateTime.ofInstant(clock.now.plusSeconds(200), ZoneOffset.UTC)),
                Timestamp.valueOf(LocalDateTime.ofInstant(clock.now.plusSeconds(1), ZoneOffset.UTC)), f3.toString());

        scheduler.runAll();

        assertThat(stream(f2).lastAttemptAt()).isNotNull();
        assertThat(stream(f2).firstLoadWaitingAt()).isNull();
        assertThat(stream(f3).leaseOwner()).isEqualTo("instancia-b");
        assertThat(stream(f3).firstLoadWaitingAt()).as("running on the other instance, not waiting").isNull();
    }

    @Test
    void aShutdownGivesBackOnlyThisInstancesLeases() {
        Timestamp until = Timestamp.valueOf(LocalDateTime.ofInstant(clock.now.plusSeconds(300), ZoneOffset.UTC));
        jdbc.update("UPDATE capture_stream SET lease_owner = ?, lease_until = ? WHERE scope_id = ?",
                captureService.leaseOwnerPrefix() + UUID.randomUUID(), until, f1.toString());
        jdbc.update("UPDATE capture_stream SET lease_owner = ?, lease_until = ? WHERE scope_id = ?",
                "outra-instancia-1234567#" + UUID.randomUUID(), until, f2.toString());

        captureService.releaseOwnLeases();

        assertThat(stream(f1).leaseOwner()).isNull();
        assertThat(stream(f1).leaseUntil()).isNull();
        assertThat(stream(f2).leaseOwner()).as("the other instance keeps its own").startsWith("outra-instancia");
        assertThat(captureService.leaseOwnerPrefix()).hasSizeLessThanOrEqualTo(24);
    }

    @Test
    void theHardDeadlineEndsTheCycleBeforeItsBudget() {
        sieg.last = 1_214_885;
        Instant reached = clock.now;

        captureService.runCycle(f3, NsuCaptureService.Trigger.SCHEDULED, reached);

        assertThat(sieg.batchCalls.get()).as("no batch after the deadline").isZero();
        assertThat(stream(f3).cursor()).isEqualTo(914_885L);
    }

    @Test
    void pastTheDeadlineTheFirstLoadsWaitAndALongTickIsAnOverrun(CapturedOutput output) {
        clock.stepMillis = 40_000; // every reading of the clock is 40 s later
        properties.setTickHardDeadlineSeconds(60);

        scheduler.runAll();

        assertThat(stream(f2).firstLoadWaitingAt()).isNotNull();
        assertThat(output.getOut()).contains("capture.nsu.tick.overrun");
        assertThat(output.getOut()).doesNotContain("chave-ficticia-tick");
    }
}
