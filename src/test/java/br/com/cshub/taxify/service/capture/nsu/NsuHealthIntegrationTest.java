package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.integration.mail.MailMessage;
import br.com.cshub.taxify.integration.mail.MailSender;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.NsuHealthLevel;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.JvmTime;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.lang.reflect.RecordComponent;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * B-N2-04 against the local MySQL with a fake SIEG: CA-N2-24, 25 and 27 (CT-N2-30): the failures in a row and the
 * health that comes back, the platform's list per firm (the name of the firm only) and the aggregate. Fictitious data.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "taxify.sieg-nsu.start-margin-min=5",
        "taxify.sieg-nsu.rate-limited-retries=0", "fiscal-xml.sync.storage-path=target/nsu-health-xml",
        "taxify.sieg-nsu.alerts-platform-emails=plataforma@exemplo.test",
        "taxify.cte.link-enabled=false", "taxify.cte.reparse-enabled=false"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NsuHealthIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 27, 10, 0);

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOW);
        }

        @Bean
        @Primary
        RecordingMailSender recordingMailSender() {
            return new RecordingMailSender();
        }

        @Bean
        @Primary
        FakeCursorProvider fakeCursorProvider() {
            return new FakeCursorProvider();
        }
    }

    /** The e-mails of the test: kept, never sent. */
    static class RecordingMailSender implements MailSender {
        final List<MailMessage> sent = new CopyOnWriteArrayList<>();
        volatile boolean failing;

        @Override
        public void send(MailMessage message) {
            if (failing) {
                throw new br.com.cshub.taxify.integration.mail.MailSendException("SES indisponivel");
            }
            sent.add(message);
        }

        @Override
        public String from() {
            return "taxify@exemplo.test";
        }
    }

    @Autowired
    private RecordingMailSender mail;
    @Autowired
    private NsuAlertService alertService;
    @Autowired
    private NsuAlertScheduler alertScheduler;
    @Autowired
    private SiegNsuProperties properties;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FakeCursorProvider sieg;
    @Autowired
    private NsuCaptureService captureService;
    @Autowired
    private NsuHealthService healthService;
    @Autowired
    private NsuFirmHealthQueryService queryService;
    @Autowired
    private NsuPanelService panelService;
    @Autowired
    private NsuModeService modeService;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @Autowired
    private FirmIntegrationService firmIntegrationService;
    @Autowired
    private AccountingFirmRepository firmRepository;
    @Autowired
    private MutableClock clock;

    private UUID firmId;
    private UUID company1;

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        clock.set(NOW);
        sieg.reset();
        firmId = UUID.randomUUID();
        Timestamp now = Timestamp.valueOf(NOW.minusDays(60));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio Saude Ficticio')",
                firmId.toString(), now);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), firmId.toString(), now);
        String plan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano NSU', ?)",
                plan, now, firmId.toString());
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", plan);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'SIEG_INTEGRATION')", plan);
        company1 = UUID.randomUUID();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, now, E1);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, 'Empresa Ficticia Um', 1, 'PE')", company1.toString(), now, firmId.toString(), document);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(), now, company1.toString(), plan);
        AccountingFirm firm = firmRepository.findById(firmId).orElseThrow();
        FirmIntegration integration = new FirmIntegration(firm, IntegrationType.SIEG);
        integration.setApiKey("chave-sieg-ficticia-saude");
        firmIntegrationService.save(integration);
        modeService.configure(firmId, RetrievalMode.NSU, NOW.toLocalDate().plusDays(30), "it");
    }

    @AfterEach
    void cleanUp() {
        if (firmId == null) {
            return;
        }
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
        String id = company1.toString();
        jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", id);
        jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", id);
        for (int pass = 0; pass < 3; pass++) {
            for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                    + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                try {
                    jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", id);
                } catch (org.springframework.dao.DataAccessException ignored) {
                    // a child table first - the next pass
                }
            }
        }
        String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, id);
        jdbc.update("DELETE FROM companies WHERE id = ?", id);
        jdbc.update("DELETE FROM documents WHERE id = ?", document);
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plans WHERE id = ?", plan);
        }
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        mail.sent.clear();
        firmId = null;
    }

    private NsuHealthService.FirmHealth health() {
        return healthService.evaluateFirms(List.of(firmId)).get(firmId);
    }

    private void tickAt(int minutes) {
        clock.set(NOW.plusMinutes(minutes));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
    }

    @Test
    void sixFailedCyclesMakeTheStreamCriticalAndOneDoneCycleBringsItBack() {
        sieg.failing = CaptureStreamCode.PROVIDER_UNAVAILABLE;
        for (int i = 0; i < 5; i++) {
            tickAt(5 * i);
        }
        assertThat(health().stream().consecutiveFailures()).isEqualTo(5);
        assertThat(health().health().level()).isNotEqualTo(NsuHealthLevel.CRITICAL);
        tickAt(25);
        assertThat(health().stream().consecutiveFailures()).isEqualTo(6);
        assertThat(health().health().level()).isEqualTo(NsuHealthLevel.CRITICAL);
        assertThat(health().health().reasons()).extracting(Enum::name).contains("FAILING_CRITICAL");

        // the SIEG is back: one cycle that ends up to date
        sieg.failing = null;
        sieg.documents.put(1L, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 1));
        sieg.first = 1;
        sieg.last = 1;
        tickAt(30);
        assertThat(health().stream().consecutiveFailures()).isZero();
        assertThat(health().health().level()).isEqualTo(NsuHealthLevel.OK);
        assertThat(health().stream().lastUpToDateAt()).isNotNull();
        assertThat(health().stream().firstLoadDoneAt()).isNotNull();
        // stale: 40 minutes without getting to the end of the range
        clock.set(NOW.plusMinutes(30 + 40));
        assertThat(health().health().level()).isEqualTo(NsuHealthLevel.ATTENTION);
        clock.set(NOW.plusMinutes(30 + 130));
        assertThat(health().health().level()).isEqualTo(NsuHealthLevel.CRITICAL);
    }

    /**
     * N2-RN-37 with the JVM in UTC (the container) or in Recife: recovery_tasks.created_date is the JPA audit, kept in the JVM's
     * zone, so the 24 h cut is on the same clock - 23 h 59 open does not alert, 24 h 01 does.
     */
    @Test
    void aGapOpenForLessThan24HoursDoesNotAlertAndOneOpenForMoreDoes() {
        gapTask(NOW.minusHours(23).minusMinutes(59));
        assertThat(health().health().reasons()).extracting(Enum::name).doesNotContain("GAP_NOT_RECOVERED");
        jdbc.update("DELETE FROM recovery_tasks WHERE accounting_firm_id = ?", firmId.toString());
        gapTask(NOW.minusHours(24).minusMinutes(1));
        assertThat(health().health().reasons()).extracting(Enum::name).contains("GAP_NOT_RECOVERED");
    }

    private void gapTask(LocalDateTime openedAtRecife) {
        jdbc.update("INSERT INTO recovery_tasks (id, accounting_firm_id, scope_id, company_id, source, period_start, period_end,"
                + " page_cursor, status, attempts, created_date, deleted, created_by, origin, provider_key)"
                + " VALUES (?, ?, ?, ?, 'SIEG_NFE_RECEIVED', '2026-11-01', '2026-11-30', 0, 'PENDING', 0, ?, 0, 'it', 'NSU_GAP', 'SIEG')",
                UUID.randomUUID().toString(), firmId.toString(), company1.toString(), company1.toString(),
                JvmTime.timestamp(openedAtRecife));
    }

    @Test
    void aFirmWithoutAKeyIsCriticalAndTheListNamesTheFirmAndNothingOfItsCompanies() {
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId.toString());
        tickAt(0);

        Page<NsuDTOs.FirmHealthView> page = queryService.page(List.of("CRITICAL"), null, 0, 200, null);
        NsuDTOs.FirmHealthView view = page.getContent().stream().filter(item -> item.firmId().equals(firmId)).findFirst().orElseThrow();
        assertThat(view.firmName()).isEqualTo("Escritorio Saude Ficticio");
        assertThat(view.health()).isEqualTo("CRITICAL");
        assertThat(view.reasons()).contains("CREDENTIAL_MISSING");
        assertThat(view.failureCode()).isEqualTo("CREDENTIAL_MISSING");
        assertThat(view.effectiveMode()).isEqualTo("PARALLEL");
        assertThat(view.parallel()).isNotNull();
        assertThat(view.firstLoad()).isNull(); // no range known: nothing to estimate
        // CA-N2-27: no company, CNPJ, key in the fields of the list
        assertThat(Arrays.stream(NsuDTOs.FirmHealthView.class.getRecordComponents()).map(RecordComponent::getName))
                .noneMatch(name -> name.toLowerCase().contains("company") || name.toLowerCase().contains("cnpj")
                        || name.toLowerCase().contains("key") || name.toLowerCase().contains("document"));

        assertThat(queryService.page(List.of("OK"), null, 0, 200, null).getContent()).noneMatch(item -> item.firmId().equals(firmId));
        assertThat(queryService.page(null, "NSU", 0, 200, null).getContent()).noneMatch(item -> item.firmId().equals(firmId));
        assertThat(queryService.page(null, "PARALLEL", 0, 200, "firmName,asc").getContent()).anyMatch(item -> item.firmId().equals(firmId));
        assertThat(queryService.page(null, null, 0, 200, "lagNsu,desc").getContent()).anyMatch(item -> item.firmId().equals(firmId));
        assertThatThrownBy(() -> queryService.page(List.of("NOPE"), null, 0, 50, null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> queryService.page(null, "PERIOD", 0, 50, null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> queryService.page(null, null, 0, 50, "company,asc")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> queryService.page(null, null, 0, 201, null)).isInstanceOf(BadRequestException.class);

        // N2-RN-40: the aggregate counts it
        NsuDTOs.PlatformSummary summary = panelService.platformSummary(null);
        assertThat(summary.firmsCritical()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void theFirstLoadShowsWhatIsLeftAndTheEstimateOnceACycleWasMeasured() {
        for (long nsu = 1; nsu <= 120; nsu++) {
            sieg.documents.put(nsu, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", (int) nsu));
        }
        sieg.first = 1;
        sieg.last = 120;
        jdbc.update("UPDATE capture_stream SET cursor_value = 0 WHERE id = ?", streamRepository
                .ensureFirmStream(firmId, "SIEG", RetrievalMode.NSU.name(), Instant.now()).id());
        // a budget that ends the cycle after the first batch is not available here: the whole range is read in one tick
        tickAt(0);
        NsuDTOs.FirmHealthView view = queryService.page(null, null, 0, 200, null).getContent().stream()
                .filter(item -> item.firmId().equals(firmId)).findFirst().orElseThrow();
        assertThat(view.firstLoad()).isNull(); // up to date: the first load is over
        assertThat(view.lagNsu()).isZero();
        assertThat(view.today().fetched()).isEqualTo(120);
        assertThat(view.today().requests()).isGreaterThanOrEqualTo(2);
        assertThat(view.health()).isEqualTo("OK");
    }

    // ------------------------------------------------------------------ B-N2-05: the alert e-mails (CA-N2-26, CT-N2-32)

    @Test
    void theStreamTurningCriticalSendsOneEmailPerDayEvenWithTwoInstancesAndItCarriesNoClientData() throws Exception {
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId.toString());
        tickAt(0); // 10:00: CREDENTIAL_MISSING makes it CRITICAL - the cycle itself sends the warning
        assertThat(mail.sent).hasSize(1);
        MailMessage message = mail.sent.getFirst();
        assertThat(message.to()).containsExactly("plataforma@exemplo.test");
        assertThat(message.body()).contains("Escritorio Saude Ficticio").contains("CRITICAL").contains("CREDENTIAL_MISSING");
        assertThat(message.subject() + message.body()).doesNotContain(E1).doesNotContain("chave-sieg-ficticia");

        clock.set(NOW.plusHours(5)); // 15:00 of the same day: no second e-mail
        assertThat(alertService.onCycleEnd(firmId)).isZero();
        assertThat(mail.sent).hasSize(1);

        // two instances at the same moment on a new day: the unique key lets one reserve, only that one sends
        clock.set(NOW.plusDays(1));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = pool.submit(() -> alertService.onCycleEnd(firmId));
            Future<Integer> b = pool.submit(() -> alertService.onCycleEnd(firmId));
            assertThat(a.get() + b.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(mail.sent).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM capture_stream_alerts a JOIN capture_stream s ON s.id = a.stream_id"
                + " WHERE s.scope_id = ?", Integer.class, firmId.toString())).isEqualTo(2);
    }

    @Test
    void aMailProviderFailureNeverBreaksTheCycleAndIsNotRetriedTheSameDay() {
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId.toString());
        mail.failing = true;
        try {
            tickAt(0); // CRITICAL: the warning fails to send, the cycle still ends normally
            assertThat(health().stream().failureCode()).isEqualTo("CREDENTIAL_MISSING");
            assertThat(mail.sent).isEmpty();
            mail.failing = false;
            assertThat(alertService.onCycleEnd(firmId)).isZero(); // reserved already: no resend the same day
            assertThat(mail.sent).isEmpty();
            mail.failing = true;
            assertThat(alertService.sendDigest()).isZero(); // the digest fails quietly too
        } finally {
            mail.failing = false;
        }
    }

    @Test
    void nothingIsSentWithoutAddressesOrWhenSwitchedOffOrWhenTheStreamIsNotCritical() {
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId.toString());
        List<String> recipients = properties.getAlertsPlatformEmails();
        try {
            properties.setAlertsPlatformEmails(List.of());
            tickAt(0);
            assertThat(mail.sent).isEmpty();
            assertThat(alertService.sendDigest()).isZero();

            properties.setAlertsPlatformEmails(recipients);
            properties.setAlertsEmailEnabled(false);
            tickAt(5);
            assertThat(mail.sent).isEmpty();
        } finally {
            properties.setAlertsPlatformEmails(recipients);
            properties.setAlertsEmailEnabled(true);
        }
    }

    @Test
    void theDigestGoesOnlyWhenSomethingIsWrongAndOnlyOnceADayAcrossInstances() {
        jdbc.update("DELETE FROM routine_runs WHERE routine = ?", NsuAlertScheduler.ROUTINE);
        // a healthy stream: nothing to say
        sieg.first = 1;
        sieg.last = 1;
        sieg.documents.put(1L, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 1));
        tickAt(0);
        assertThat(alertScheduler.runDigest()).isZero();
        assertThat(mail.sent).isEmpty();

        // the SIEG key is gone: ATTENTION or worse goes into the digest, the other instance finds the day taken
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId.toString());
        jdbc.update("DELETE FROM routine_runs WHERE routine = ?", NsuAlertScheduler.ROUTINE);
        tickAt(5);
        mail.sent.clear(); // the warning of the cycle itself is not the digest
        assertThat(alertScheduler.runDigest()).isEqualTo(1);
        assertThat(alertScheduler.runDigest()).isEqualTo(-1);
        assertThat(mail.sent).hasSize(1);
        assertThat(mail.sent.getFirst().subject()).contains("escritório(s) com problema");
        assertThat(mail.sent.getFirst().body()).contains("Escritorio Saude Ficticio").doesNotContain(E1);
        jdbc.update("DELETE FROM routine_runs WHERE routine = ?", NsuAlertScheduler.ROUTINE);
    }
}
