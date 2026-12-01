package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import br.com.cshub.taxify.service.capture.CaptureCountsService;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-N2-02 on the local MySQL: a document only in the period mode for more than 24 h fails C1 (CA-N2-04) and, once the
 * NSU has it, the same day's run replaces the row with PASSED; 30 days passed across a month turn make the criterion
 * ready and CRITERIA_MET ends the parallel; the report; two instances at the daily run (CA-N2-10); the platform's
 * queued run; the NFC-e/CT-e counts kept (CA-N2-07) and the sweep's old events counted (C3). Fictitious data only.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-",
        // N2-RN-17: the NSU is only turned on for a new firm with CERT_ENCRYPTION_KEY (fictitious here)
        "taxify.secrets.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=", "taxify.integration-key.backfill-on-startup=false"})
class ParallelCheckIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private Clock clock;
    @Autowired
    private NsuModeService modeService;
    @Autowired
    private NsuParallelCheckService checkService;
    @Autowired
    private NsuParallelCheckScheduler scheduler;
    @Autowired
    private NsuParallelReportService reportService;
    @Autowired
    private NsuPanelService panelService;
    @Autowired
    private NsuParallelCheckRepository checkRepository;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private FiscalXmlIntegrationService ingestion;
    @Autowired
    private CaptureCountsService countsService;
    @Autowired
    private NsuPeriodEventsRecorder eventsRecorder;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private ObjectMapper json;

    private UUID firmId;
    private UUID company;
    private String streamId;

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        firmId = UUID.randomUUID();
        Timestamp created = Timestamp.valueOf(LocalDateTime.now(clock).minusDays(90));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio Criterio')",
                firmId.toString(), created);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), firmId.toString(), created);
        String plan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano', ?)",
                plan, created, firmId.toString());
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", plan);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'SIEG_INTEGRATION')", plan);
        company = UUID.randomUUID();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, created, NsuXmls.E1);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, 'Empresa Ficticia Criterio', 1, 'PE')", company.toString(), created,
                firmId.toString(), document);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(), created,
                company.toString(), plan);
        // N2-RN-18: the NSU only goes on with a SIEG key (fictitious, one per firm)
        jdbc.update("INSERT INTO firm_integrations (id, accounting_firm_id, type, api_key, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'SIEG', ?, 0, NOW(), 'it')", UUID.randomUUID().toString(), firmId.toString(), "chave-ficticia-" + firmId);
        modeService.configure(firmId, RetrievalMode.NSU, null, "it");
        jdbc.update("UPDATE firm_capture_providers SET valid_from = ? WHERE accounting_firm_id = ?",
                LocalDate.now(clock).minusDays(60), firmId.toString());
        streamId = streamRepository.ensureFirmStream(firmId, "SIEG", "NSU", Instant.now()).id();
        // first load over three days ago, no failure; yesterday every tick up to date
        jdbc.update("UPDATE capture_stream SET cursor_value = 100, provider_last_cursor = 100, first_load_done_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusDays(3)), streamId);
        jdbc.update("INSERT INTO capture_stream_daily_stats (id, stream_id, stat_date, ticks, ticks_up_to_date, created_date)"
                + " VALUES (?, ?, ?, 288, 288, NOW())", UUID.randomUUID().toString(), streamId, LocalDate.now(clock).minusDays(1));
    }

    @AfterEach
    void cleanUp() {
        if (firmId == null) {
            return;
        }
        String firm = firmId.toString();
        jdbc.update("DELETE FROM nsu_parallel_checks WHERE firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM capture_stream_daily_stats WHERE stream_id = ?", streamId);
        jdbc.update("DELETE FROM capture_read_failures WHERE stream_id = ?", streamId);
        jdbc.update("DELETE FROM capture_stream_alerts WHERE stream_id = ?", streamId);
        jdbc.update("DELETE FROM capture_stream WHERE id = ?", streamId);
        String id = company.toString();
        jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", id);
        jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", id);
        for (int pass = 0; pass < 3; pass++) {
            for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                    + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                try {
                    jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", id);
                } catch (DataAccessException ignored) {
                    // a child table first - the next pass
                }
            }
        }
        jdbc.update("DELETE FROM recovery_tasks WHERE accounting_firm_id = ?", firm);
        String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, id);
        jdbc.update("DELETE FROM companies WHERE id = ?", id);
        jdbc.update("DELETE FROM documents WHERE id = ?", document);
        jdbc.update("DELETE FROM plan_services WHERE plan_id IN (SELECT id FROM plans WHERE accounting_firm_id = ?)", firm);
        jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    private void ingest(byte[] xml, RetrievalMode mode) {
        Company entity = companyRepository.findById(company).orElseThrow();
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                ingestion.ingestCaptured(entity, List.of(xml), DocumentSourceKey.SIEG, mode));
    }

    private static String recentIssue() {
        return OffsetDateTime.now(ZoneOffset.ofHours(-3)).minusHours(2).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    @Test
    void caN204ADocumentOnlyInThePeriodFor30HoursFailsC1AndTheSameDayRunReplacesTheRow() {
        byte[] xml = NsuXmls.nfe(NsuXmls.E1, NsuXmls.OUTSIDER, recentIssue(), 901);
        ingest(xml, RetrievalMode.PERIOD);
        jdbc.update("UPDATE fiscal_document_sources s JOIN fiscal_documents d ON d.id = s.document_id SET s.first_seen_at = ?"
                + " WHERE d.company_id = ?", Timestamp.valueOf(LocalDateTime.now(clock).minusHours(30)), company.toString());

        NsuParallelCheckRepository.CheckRow failed = checkService.run(firmId, false).orElseThrow();
        assertThat(failed.result()).isEqualTo("FAILED");
        assertThat(failed.onlyPeriodNfe()).isEqualTo(1);
        assertThat(failed.failingChecks()).isEqualTo("C1");
        assertThat(failed.countsMissing()).as("no count: no data, not a failure").isEqualTo(1);

        ingest(xml, RetrievalMode.NSU);
        NsuParallelCheckRepository.CheckRow passed = checkService.run(firmId, false).orElseThrow();
        assertThat(passed.result()).isEqualTo("PASSED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM nsu_parallel_checks WHERE firm_id = ?", Integer.class,
                firmId.toString())).as("one row per day").isEqualTo(1);
        assertThat(passed.upToDateRatio()).isEqualByComparingTo("1.0000");
    }

    @Test
    void ctN209ABlockedFirmGetsASkippedDay() {
        assertThat(checkService.run(firmId, true).orElseThrow().result()).isEqualTo("SKIPPED");
    }

    @Test
    void thirtyDaysPassedAcrossAMonthTurnMakeItReadyAndCriteriaMetEndsTheParallel() {
        LocalDate today = LocalDate.now(clock);
        // 30 dias antes do dia 1º ficam todos no mês anterior (sem virada de mês): nesse dia o teste usa 31
        int days = today.getDayOfMonth() == 1 ? 31 : 30;
        for (int i = 1; i <= days; i++) {
            jdbc.update("INSERT INTO nsu_parallel_checks (id, firm_id, check_date, result, stream_healthy, up_to_date_ratio,"
                    + " created_by, created_date) VALUES (?, ?, ?, 'PASSED', 1, 1.0000, 'it', NOW())", UUID.randomUUID().toString(),
                    firmId.toString(), today.minusDays(i));
        }
        NsuDTOs.CaptureProvider provider = panelService.providerOf(firmId);
        assertThat(provider.streakDays()).isEqualTo(days);
        assertThat(provider.ready()).isTrue();

        NsuDTOs.ParallelReport report = reportService.platformReport(firmId, 60);
        assertThat(report.ready()).isTrue();
        assertThat(report.crossesMonthTurn()).isTrue();
        assertThat(report.days()).hasSize(days);
        assertThat(report.days().getFirst().checkDate()).isEqualTo(today.minusDays(1));
        JsonNode body = json.valueToTree(report);
        assertThat(body.at("/days/0/checks/onlyPeriodByType").has("NFSE")).isTrue();
        assertThat(body.at("/days/0/checks/countShortfallByType").has("NFSE")).isFalse();
        assertThat(body.at("/days/0/checks/upToDateRatio").decimalValue()).isEqualByComparingTo("1.0000");

        NsuDTOs.CaptureProvider exited = panelService.exitParallel(firmId, new NsuDTOs.ParallelExitRequest("CRITERIA_MET", null),
                "tony.plataforma");
        assertThat(exited.effectiveMode()).isEqualTo("NSU");
        assertThat(exited.parallelExit().kind()).isEqualTo("CRITERIA_MET");
        String snapshot = jdbc.queryForObject("SELECT parallel_exit_snapshot FROM firm_capture_providers WHERE accounting_firm_id = ?",
                String.class, firmId.toString());
        assertThat(json.readTree(snapshot).get("streakDays").asInt()).isEqualTo(days);

        // N2-RN-03: back to the parallel - the streak starts again today
        NsuDTOs.CaptureProvider back = panelService.configure(firmId,
                new NsuDTOs.CaptureProviderRequest(null, "NSU", today.plusDays(15), null), "it");
        assertThat(back.effectiveMode()).isEqualTo("PARALLEL");
        assertThat(back.streakDays()).isZero();
    }

    @Test
    void caN210TwoInstancesAtTheDailyRunRunItOnce() throws Exception {
        jdbc.update("DELETE FROM routine_runs WHERE routine = ? AND run_date = ?", NsuParallelCheckScheduler.ROUTINE,
                LocalDate.now(clock));
        CountDownLatch start = new CountDownLatch(1);
        Callable<Integer> run = () -> {
            start.await();
            return scheduler.runDaily();
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = pool.submit(run);
            Future<Integer> b = pool.submit(run);
            start.countDown();
            List<Integer> results = List.of(a.get(), b.get());
            assertThat(results).containsOnlyOnce(-1);
        } finally {
            pool.shutdownNow();
            jdbc.update("DELETE FROM routine_runs WHERE routine = ? AND run_date = ?", NsuParallelCheckScheduler.ROUTINE,
                    LocalDate.now(clock));
        }
        assertThat(jdbc.queryForObject("SELECT result FROM nsu_parallel_checks WHERE firm_id = ? AND check_date = ?", String.class,
                firmId.toString(), LocalDate.now(clock))).isEqualTo("PASSED");
    }

    @Test
    void theQueuedRunIsDoneByTheMinuteRoutine() {
        assertThat(reportService.queueRun(firmId, "tony.plataforma").queued()).isTrue();
        assertThat(jdbc.queryForObject("SELECT result FROM nsu_parallel_checks WHERE firm_id = ?", String.class,
                firmId.toString())).isEqualTo("QUEUED");
        assertThat(reportService.platformReport(firmId, null).days()).as("a queued day is no result").isEmpty();

        assertThat(scheduler.runQueued()).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT result, run_requested_at FROM nsu_parallel_checks WHERE firm_id = ?",
                firmId.toString())).containsEntry("result", "PASSED").containsEntry("run_requested_at", null);

        // asked again: the day keeps its result while the request waits, and a request that fails keeps it too
        reportService.queueRun(firmId, "tony.plataforma");
        assertThat(jdbc.queryForObject("SELECT result FROM nsu_parallel_checks WHERE firm_id = ?", String.class,
                firmId.toString())).isEqualTo("PASSED");
        assertThat(reportService.platformReport(firmId, null).days()).hasSize(1);
        jdbc.update("UPDATE firm_capture_providers SET enabled = 0 WHERE accounting_firm_id = ?", firmId.toString());
        scheduler.runQueued(); // the firm left the parallel: nothing evaluated
        assertThat(jdbc.queryForMap("SELECT result, run_requested_at FROM nsu_parallel_checks WHERE firm_id = ?",
                firmId.toString())).containsEntry("result", "PASSED").containsEntry("run_requested_at", null);
    }

    @Test
    void aRequestTakenByAnInstanceThatDiedIsTakenAgainAfterTheStaleTime() {
        reportService.queueRun(firmId, "tony.plataforma");
        jdbc.update("UPDATE nsu_parallel_checks SET run_claimed_at = ? WHERE firm_id = ?",
                Timestamp.valueOf(LocalDateTime.now(clock).minusMinutes(5)), firmId.toString());
        scheduler.runQueued();
        assertThat(jdbc.queryForObject("SELECT result FROM nsu_parallel_checks WHERE firm_id = ?", String.class,
                firmId.toString())).as("taken 5 min ago: still the other instance's").isEqualTo("QUEUED");
        jdbc.update("UPDATE nsu_parallel_checks SET run_claimed_at = ? WHERE firm_id = ?",
                Timestamp.valueOf(LocalDateTime.now(clock).minusMinutes(61)), firmId.toString());
        scheduler.runQueued();
        assertThat(jdbc.queryForObject("SELECT result FROM nsu_parallel_checks WHERE firm_id = ?", String.class,
                firmId.toString())).isEqualTo("PASSED");
    }

    @Test
    void caN207TheNfceAndCteCountsAreKeptAndTheSweepsOldEventsCounted() {
        Company entity = companyRepository.findById(company).orElseThrow();
        YearMonth month = YearMonth.now(clock);
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                countsService.recordOtherTypeCounts(entity, CaptureSide.RECEIVED, month, 12, 30));
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT document_type, provider_total FROM capture_period_counts"
                + " WHERE company_id = ? ORDER BY document_type", company.toString());
        assertThat(rows).extracting(row -> row.get("document_type") + "=" + row.get("provider_total"))
                .containsExactly("CTE=30", "NFCE=12");

        eventsRecorder.oldEventsFound(firmId, 1);
        assertThat(jdbc.queryForObject("SELECT period_events_found FROM capture_stream_daily_stats WHERE stream_id = ?"
                + " AND stat_date = ?", Integer.class, streamId, LocalDate.now(clock))).isEqualTo(1);
    }
}
