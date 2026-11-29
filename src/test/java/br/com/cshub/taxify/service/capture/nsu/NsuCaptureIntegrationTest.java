package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.domain.capture.nsu.NsuAdvance;
import br.com.cshub.taxify.domain.capture.nsu.NsuCounters;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.enumerated.CaptureLane;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.sql.PreparedStatement;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.capture.ProviderRateLimiter;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.stream.Stream;
import java.io.IOException;
import java.io.UncheckedIOException;
import br.com.cshub.taxify.support.IntegrationTest;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.E2;
import static br.com.cshub.taxify.support.NsuXmls.OTHER;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The NSU stream against the local MySQL with a fake SIEG (Q-NSU-1 in part): CT-NSU-01 to 06, 12, 13, 15, 16 and
 * 35, CA-NSU-06, 07, 14, 18 and 31. Fictitious data only; never the real SIEG.
 */
@IntegrationTest
@SpringBootTest(properties = {
        "taxify.saas.purge-enabled=false", "taxify.saas.trial-notice-enabled=false",
        "fiscal-xml.sync.storage-path=target/nsu-it-xml",
        "fiscal-xml.sync.enabled=false", "fiscal-xml.rectification.enabled=false", "fiscal-xml.purge.enabled=false",
        "sefaz.dist.enabled=false", "taxify.sefaz-cte.enabled=false", "nfse.adn.enabled=false", "audit.enabled=false", "pendencies.enabled=false",
        "acessorias.sync-enabled=false", "billing.sync-enabled=false", "efisco.sync.enabled=false",
        "efisco.certidao.enabled=false", "taxify.cte.link-enabled=false", "taxify.cte.reparse-enabled=false",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "taxify.sieg-nsu.max-retries=2",
        "taxify.sieg-nsu.start-margin-min=5", "taxify.sieg-nsu.rate-limited-retries=3",
        "spring.datasource.hikari.maximum-pool-size=6",
        // a row lock not granted fails in 3 s instead of 50 (the lock wait test of B-N2-09)
        "spring.datasource.hikari.connection-init-sql=SET SESSION innodb_lock_wait_timeout = 3"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NsuCaptureIntegrationTest {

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
        FakeCursorProvider fakeCursorProvider() {
            return new FakeCursorProvider();
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FakeCursorProvider sieg;
    @Autowired
    private NsuCaptureService captureService;
    @Autowired
    private NsuLotWriter lotWriter;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @Autowired
    private CaptureReadFailureRepository failureRepository;
    @Autowired
    private ProviderRateLimiter rateLimiter;
    @Autowired
    private NsuModeService modeService;
    @Autowired
    private FirmIntegrationService firmIntegrationService;
    @Autowired
    private AccountingFirmRepository firmRepository;
    @Autowired
    private MutableClock clock;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private FiscalXmlIntegrationService ingestion;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private DataSource dataSource;

    private UUID firmId;
    private UUID company1;
    private UUID company2;
    private final List<UUID> companies = new ArrayList<>();

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        clock.set(NOW);
        sieg.reset();
        firmId = UUID.randomUUID();
        Timestamp now = Timestamp.valueOf(NOW.minusDays(60));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio NSU Ficticio')",
                firmId.toString(), now);
        String plan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano NSU', ?)",
                plan, now, firmId.toString());
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", plan);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'SIEG_INTEGRATION')", plan);
        company1 = company(E1, "Empresa Ficticia Um", plan, NOW.minusDays(60));
        company2 = company(E2, "Empresa Ficticia Dois", plan, NOW.minusDays(60));
        AccountingFirm firm = firmRepository.findById(firmId).orElseThrow();
        FirmIntegration integration = new FirmIntegration(firm, IntegrationType.SIEG);
        integration.setApiKey("chave-sieg-ficticia-nsu");
        firmIntegrationService.save(integration);
    }

    private UUID company(String cnpj, String name, String plan, LocalDateTime createdAt) {
        UUID id = UUID.randomUUID();
        String document = UUID.randomUUID().toString();
        Timestamp created = Timestamp.valueOf(createdAt);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, created, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, 1, 'PE')", id.toString(), created, firmId.toString(), document, name);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(), created, id.toString(), plan);
        companies.add(id);
        return id;
    }

    @AfterEach
    void cleanUp() {
        if (firmId == null) {
            return;
        }
        String firm = firmId.toString();
        for (String stream : jdbc.queryForList("SELECT id FROM capture_stream WHERE scope_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM capture_stream_daily_stats WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_read_failures WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_stream_alerts WHERE stream_id = ?", stream);
        }
        jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
        jdbc.update("DELETE FROM provider_rate_slots WHERE scope_key = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM recovery_tasks WHERE accounting_firm_id = ?", firm);
        for (UUID company : companies) {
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
            String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, id);
            jdbc.update("DELETE FROM companies WHERE id = ?", id);
            jdbc.update("DELETE FROM documents WHERE id = ?", document);
        }
        companies.clear();
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plans WHERE id = ?", plan);
        }
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        firmId = null;
    }

    private CaptureStreamRepository.Stream stream() {
        return streamRepository.ensureFirmStream(firmId, "SIEG", RetrievalMode.NSU.name(), Instant.now());
    }

    private void cursorAt(long cursor) {
        stream();
        jdbc.update("UPDATE capture_stream SET cursor_value = ? WHERE scope_id = ?", cursor, firmId.toString());
    }

    private Map<String, Object> stats() {
        String stream = stream().id();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM capture_stream_daily_stats WHERE stream_id = ?", stream);
        return rows.isEmpty() ? Map.of() : rows.getFirst();
    }

    private int documentsOf(UUID company) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, company.toString());
    }

    // ------------------------------------------------------------------ CT-NSU-01, 02, 03, 05

    @Test
    void aTickStoresTheFirmDocumentsAppliesTheEventAndCountsTheRest() {
        cursorAt(100);
        String cancelledKey = NsuXmls.key(E1, "2611", "55", 101);
        for (int i = 0; i < 6; i++) {
            sieg.documents.put(101L + i, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 101 + i));
        }
        sieg.documents.put(107L, NsuXmls.nfe("65", E2, null, "2026-11-11T10:00:00-03:00", 7, "5102", "50.00"));
        sieg.documents.put(108L, NsuXmls.cte("57", OUTSIDER, OTHER, OTHER, null, E1, "2026-11-12T10:00:00-03:00", 8, List.of()));
        sieg.documents.put(109L, NsuXmls.cancellation(cancelledKey, E1, "2026-11-20T10:00:00-03:00"));
        sieg.documents.put(110L, NsuXmls.cfe());
        sieg.documents.put(111L, NsuXmls.nfe(OUTSIDER, OTHER, "2026-11-10T10:00:00-03:00", 99));
        sieg.first = 1;
        sieg.last = 111;

        NsuCaptureService.CycleResult result = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(result.status()).isEqualTo(NsuCaptureService.Status.DONE);
        assertThat(result.cursorTo()).isEqualTo(111);
        assertThat(result.upToDate()).isTrue();
        assertThat(sieg.batchCalls.get()).isEqualTo(1);
        assertThat(sieg.singleCalls.get()).isZero();
        assertThat(documentsOf(company1)).isEqualTo(7);
        assertThat(documentsOf(company2)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT document_type FROM fiscal_documents WHERE company_id = ?", String.class,
                company2.toString())).isEqualTo("NFCE");
        assertThat(jdbc.queryForMap("SELECT company_role, direction FROM fiscal_documents WHERE company_id = ? AND document_type = 'CTE'",
                company1.toString())).containsEntry("company_role", "TAKER").containsEntry("direction", "INBOUND");
        assertThat(jdbc.queryForObject("SELECT status FROM fiscal_documents WHERE company_id = ? AND access_key = ?", String.class,
                company1.toString(), cancelledKey)).isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_sources WHERE company_id IN (?, ?)"
                + " AND source = 'SIEG' AND retrieval_mode = 'NSU'", Integer.class, company1.toString(), company2.toString())).isEqualTo(8);
        // CT-NSU-02/35: the outsider's note left nothing - no row in any company of the firm
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE access_key = ? AND company_id IN (?, ?)",
                Integer.class, NsuXmls.key(OUTSIDER, "2611", "55", 99), company1.toString(), company2.toString())).isZero();
        Map<String, Object> stats = stats();
        assertThat(stats).containsEntry("fetched", 11).containsEntry("stored_new", 8).containsEntry("events_stored", 1)
                .containsEntry("unsupported_cfe", 1).containsEntry("unmatched", 1).containsEntry("parse_errors", 0);
        assertThat(((Number) stats.get("requests")).intValue()).isEqualTo(2); // the range and the batch
        assertThat(stream().cursor()).isEqualTo(111);
        assertThat(stream().leaseOwner()).isNull();
    }

    @Test
    void aNoteBetweenTwoCompaniesIsStoredOncePerCompanyAndAgainChangesNothing() {
        cursorAt(0);
        sieg.documents.put(1L, NsuXmls.nfe(E1, E2, "2026-11-10T10:00:00-03:00", 1));
        sieg.last = 1;
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(documentsOf(company1)).isEqualTo(1);
        assertThat(documentsOf(company2)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT company_role FROM fiscal_documents WHERE company_id = ?", String.class,
                company2.toString())).isEqualTo("RECIPIENT");

        // CT-NSU-05: the same NSU again (the cursor put back) stores nothing new
        cursorAt(0);
        clock.set(NOW.plusMinutes(20));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(documentsOf(company1)).isEqualTo(1);
        assertThat(((Number) stats().get("duplicated")).intValue()).isEqualTo(2);
    }

    // ------------------------------------------------------------------ events of the national NFS-e (FD-RN-07, NSU-RN-06)

    @Test
    void theNationalNfseEventsCancelTheNoteInAnyOrderAndTheOutsidersOnesLeaveNothing() {
        cursorAt(0);
        String early = NsuXmls.nfseKey(E1, 201);
        String shared = NsuXmls.nfseKey(E1, 202);
        // the cancellation before its note: kept by the key and applied when the note arrives
        sieg.documents.put(1L, NsuXmls.nfseEvent("101101", early, E1, "2026-11-20T10:00:00-03:00"));
        sieg.documents.put(2L, NsuXmls.nfse(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 201));
        // a note of E1 to E2: one row per company
        sieg.documents.put(3L, NsuXmls.nfse(E1, E2, "2026-11-10T10:00:00-03:00", 202));
        // P-NSU-09: the event of somebody who is no client is discarded in memory
        sieg.documents.put(4L, NsuXmls.nfseEvent("101101", NsuXmls.nfseKey(OUTSIDER, 203), OUTSIDER, "2026-11-20T10:00:00-03:00"));
        sieg.first = 1;
        sieg.last = 4;

        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(jdbc.queryForObject("SELECT status FROM fiscal_documents WHERE company_id = ? AND access_key = ?", String.class,
                company1.toString(), early)).isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("SELECT canceled_at FROM fiscal_documents WHERE company_id = ? AND access_key = ?",
                LocalDateTime.class, company1.toString(), early)).isEqualTo(LocalDateTime.of(2026, 11, 20, 10, 0));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_events e JOIN fiscal_documents d ON d.id = e.document_id"
                + " WHERE e.company_id = ? AND e.access_key = ? AND e.event_type = '101101'", Integer.class, company1.toString(), early))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_events WHERE access_key = ?", Integer.class,
                NsuXmls.nfseKey(OUTSIDER, 203))).isZero();
        Map<String, Object> stats = stats();
        assertThat(stats).containsEntry("events_stored", 1).containsEntry("unmatched", 1).containsEntry("parse_errors", 0);

        // the substitution of the shared note, later: the provider by the author, the taker because it holds the key
        sieg.documents.put(5L, NsuXmls.nfseEvent("105102", shared, E1, "2026-11-21T09:00:00-03:00"));
        sieg.last = 5;
        clock.set(NOW.plusMinutes(20));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(jdbc.queryForList("SELECT status FROM fiscal_documents WHERE access_key = ? AND company_id IN (?, ?)", String.class,
                shared, company1.toString(), company2.toString())).containsExactly("CANCELED", "CANCELED");
        assertThat(((Number) stats().get("parse_errors")).intValue()).isZero();
    }

    // ------------------------------------------------------------------ CT-NSU-12, 15, 16 (NSU-RN-07a, 10)

    @Test
    void aShortBatchIsAskedOneByOneAndAMissingNsuIsSkippedAtOnceWhileTheCycleGoesOn() {
        cursorAt(0);
        // a stream held by the old rule (the cursor stopped before NSU 4): the new advance clears it
        jdbc.update("UPDATE capture_stream SET missing_cursor = 4, missing_attempts = 3 WHERE scope_id = ?", firmId.toString());
        documents(60);
        sieg.gone.add(4L);
        sieg.last = 60;

        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        // NSU-RN-10: NSU 4 is skipped at once and the next batch (51..60) runs in the same cycle
        assertThat(sieg.batchCalls.get()).isEqualTo(2);
        assertThat(sieg.singleCalls.get()).isEqualTo(50); // the short batch one by one; no reconsulta yet (due in 5 min)
        assertThat(documentsOf(company1)).isEqualTo(59);
        assertThat(stream().cursor()).isEqualTo(60);
        assertThat(stream().missingCursor()).isNull();
        assertThat(stream().missingAttempts()).isZero();
        assertThat(stream().warningCode()).isEqualTo("NSU_SKIPPED");
        assertThat(((Number) stats().get("skipped_nsu")).intValue()).isEqualTo(1);
        assertThat(notDelivered()).containsExactly(Map.of("nsu", 4L, "status", "PENDING", "attempts", 0, "lot_from", 1L,
                "lot_to", 50L, "content", 0));
    }

    @Test
    void threeNsusMissingInTheMiddleOfABatchAreAllSkippedAndRecorded() {
        // CT-NSU-12 (scaled): 1..50 without 20, 21 and 35; the cursor passes them and 51..60 come in the same cycle
        cursorAt(0);
        documents(60);
        sieg.gone.addAll(List.of(20L, 21L, 35L));
        sieg.last = 60;

        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(stream().cursor()).isEqualTo(60);
        assertThat(documentsOf(company1)).isEqualTo(57);
        assertThat(((Number) stats().get("skipped_nsu")).intValue()).isEqualTo(3);
        assertThat(notDelivered()).extracting(row -> row.get("nsu")).containsExactly(20L, 21L, 35L);
        assertThat(notDelivered()).allSatisfy(row -> assertThat(row.get("status")).isEqualTo("PENDING"));
    }

    @Test
    void theReconsultaFindsTheNsuLaterStoresItAndResolvesTheRow() {
        cursorAt(0);
        documents(10);
        sieg.gone.add(4L);
        sieg.last = 10;
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(documentsOf(company1)).isEqualTo(9);

        // the provider delivers NSU 4 now; the reconsulta is due 5 min after the skip
        sieg.gone.clear();
        sieg.singleCalls.set(0);
        clock.set(NOW.plusMinutes(6));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isEqualTo(1);
        assertThat(documentsOf(company1)).isEqualTo(10);
        assertThat(stream().cursor()).isEqualTo(10);
        assertThat(notDelivered()).singleElement().satisfies(row -> {
            assertThat(row.get("status")).isEqualTo("RESOLVED");
            assertThat(row.get("attempts")).isEqualTo(1);
        });
    }

    @Test
    void aReconsultaThatNeverFindsTheNsuWaitsLongerThenExpires() {
        // max-retries=2 in this class: two empty reconsultas and the row expires (GAP_NOT_RECOVERED for 24 h)
        cursorAt(0);
        documents(10);
        sieg.gone.add(4L);
        sieg.last = 10;
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        sieg.singleCalls.set(0);

        clock.set(NOW.plusMinutes(6));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isEqualTo(1);
        assertThat(notDelivered()).singleElement().satisfies(row -> {
            assertThat(row.get("status")).isEqualTo("STILL_FAILING");
            assertThat(row.get("attempts")).isEqualTo(1);
        });

        // the next one waits 10 min: not due 5 min later
        clock.set(NOW.plusMinutes(11));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isEqualTo(1);

        clock.set(NOW.plusMinutes(17));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isEqualTo(2);
        assertThat(notDelivered()).singleElement().satisfies(row -> {
            assertThat(row.get("status")).isEqualTo("EXPIRED");
            assertThat(row.get("attempts")).isEqualTo(2);
        });
        assertThat(stream().cursor()).isEqualTo(10);
        Instant at = clock.instant();
        CaptureReadFailureRepository.OpenCounts counts = failureRepository.openCounts(List.of(stream().id()),
                at.minusSeconds(48 * 3600), at.minusSeconds(24 * 3600)).get(stream().id());
        assertThat(counts.notDeliveredLost()).isEqualTo(1);
        assertThat(counts.open()).isZero();

        // expired: never asked again
        clock.set(NOW.plusHours(3));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isEqualTo(2);
    }

    private void documents(int count) {
        for (long nsu = 1; nsu <= count; nsu++) {
            sieg.documents.put(nsu, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", (int) nsu));
        }
    }

    /** The NOT_DELIVERED rows of the stream, by NSU; {@code content} = the columns that would name the document. */
    private List<Map<String, Object>> notDelivered() {
        return jdbc.queryForList("SELECT nsu, status, attempts, lot_from, lot_to,"
                + " (root_element IS NOT NULL) + (root_namespace IS NOT NULL) + (ingestion_reason IS NOT NULL) AS content"
                + " FROM capture_read_failures WHERE stream_id = ? AND reason = 'NOT_DELIVERED' ORDER BY nsu", stream().id())
                .stream().map(row -> Map.<String, Object>of("nsu", ((Number) row.get("nsu")).longValue(),
                        "status", row.get("status"), "attempts", ((Number) row.get("attempts")).intValue(),
                        "lot_from", ((Number) row.get("lot_from")).longValue(), "lot_to", ((Number) row.get("lot_to")).longValue(),
                        "content", ((Number) row.get("content")).intValue())).toList();
    }

    // ------------------------------------------------------------------ CT-NSU-13, 16 (NSU-RN-22, 23)

    @Test
    void theFirstLoadStartsOneMarginBeforeTheLimitAndDiscardsTheOlderOnes() {
        for (long nsu = 1; nsu <= 200; nsu++) {
            String issued = nsu < 120 ? "2026-09-20T10:00:00-03:00" : "2026-11-02T10:00:00-03:00";
            sieg.documents.put(nsu, NsuXmls.nfe(E1, OUTSIDER, issued, (int) nsu));
        }
        sieg.last = 200;

        NsuCaptureService.CycleResult result = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        CaptureStreamRepository.Stream stream = stream();
        assertThat(stream.startSearchPoint()).isEqualTo(120);
        assertThat(stream.startSearchCursor()).isEqualTo(114);  // 120 - margin 5 - 1
        assertThat(stream.startSearchLimitDate()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(result.cursorTo()).isEqualTo(200);
        assertThat(documentsOf(company1)).isEqualTo(81);
        Map<String, Object> stats = stats();
        assertThat(stats).containsEntry("discarded_too_old", 5).containsEntry("stored_new", 81);
        assertThat(((Number) stats.get("search_requests")).intValue()).isBetween(7, 10);
    }

    @Test
    void aGapRepositionsAndQueuesTheMonthsOfTheReachOnly() {
        // CT-NSU-06: cursor 10, range 50..100 (11..49 expired)
        cursorAt(10);
        for (long nsu = 50; nsu <= 100; nsu++) {
            sieg.documents.put(nsu, NsuXmls.nfe(E1, OUTSIDER, nsu < 80 ? "2026-09-20T10:00:00-03:00" : "2026-11-02T10:00:00-03:00",
                    (int) nsu));
        }
        sieg.first = 50;
        sieg.last = 100;

        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        CaptureStreamRepository.Stream stream = stream();
        assertThat(stream.warningCode()).isEqualTo("NSU_GAP");
        assertThat(stream.gapFrom()).isEqualTo(11);
        assertThat(stream.gapTo()).isEqualTo(74); // 80 - 5 - 1
        assertThat(jdbc.queryForList("SELECT DISTINCT DATE_FORMAT(period_start, '%Y-%m') FROM recovery_tasks"
                + " WHERE accounting_firm_id = ? AND origin = 'NSU_GAP' ORDER BY 1", String.class, firmId.toString()))
                .containsExactly("2026-10", "2026-11");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recovery_tasks WHERE accounting_firm_id = ? AND origin = 'NSU_GAP'",
                Integer.class, firmId.toString())).isEqualTo(8); // 2 companies x 2 months x 2 sides
        assertThat(((Number) stats().get("repositioned_nsus")).intValue()).isEqualTo(64);
    }

    // ------------------------------------------------------------------ CA-NSU-06, 07 (NSU-RN-08)

    @Test
    void anotherInstanceHoldingTheStreamMakesTheTickBusyWithoutAnyCall() {
        cursorAt(0);
        sieg.last = 5;
        jdbc.update("UPDATE capture_stream SET lease_owner = 'outra-instancia', lease_until = ? WHERE scope_id = ?",
                Timestamp.valueOf(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).plusMinutes(4)), firmId.toString());

        NsuCaptureService.CycleResult result = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(result.status()).isEqualTo(NsuCaptureService.Status.BUSY);
        assertThat(sieg.rangeCalls.get() + sieg.batchCalls.get()).isZero();
        assertThat(stream().leaseOwner()).isEqualTo("outra-instancia");
    }

    @Test
    void twoCyclesOfTheSameInstanceAtTheSameTimeNeverShareTheLease() throws Exception {
        cursorAt(0);
        sieg.documents.put(1L, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 1));
        sieg.last = 1;
        sieg.rangeDelayMillis = 1_500;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<NsuCaptureService.CycleResult> first = pool.submit(
                    () -> captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED));
            Thread.sleep(400);
            Future<NsuCaptureService.CycleResult> second = pool.submit(
                    () -> captureService.runCycle(firmId, NsuCaptureService.Trigger.SYNC_NOW));
            assertThat(second.get().status()).isEqualTo(NsuCaptureService.Status.BUSY);
            assertThat(first.get().status()).isEqualTo(NsuCaptureService.Status.DONE);
        } finally {
            pool.shutdownNow();
        }
        assertThat(documentsOf(company1)).isEqualTo(1);
        assertThat(sieg.rangeCalls.get()).isEqualTo(1);
    }

    @Test
    void aPoisonedXmlInTheMiddleOfTheBatchIsSkippedAfterTheRetriesAndTheCursorGoesOn() {
        cursorAt(0);
        for (long nsu = 1; nsu <= 5; nsu++) {
            sieg.documents.put(nsu, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", (int) nsu));
        }
        // a number longer than its column: the row breaks only on the write, not on the parser nor on the invariants
        String poisoned = new String(NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 3), StandardCharsets.UTF_8)
                .replace("<nNF>3</nNF>", "<nNF>" + "9".repeat(60) + "</nNF>");
        sieg.documents.put(3L, poisoned.getBytes(StandardCharsets.UTF_8));
        sieg.last = 5;

        NsuCaptureService.CycleResult first = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(first.cursorTo()).isEqualTo(0);
        assertThat(documentsOf(company1)).isZero();
        assertThat(stream().failureCode()).isEqualTo("STORE_FAILED");

        // max-retries=2: the second tick takes the documents one by one, skips the poisoned one and moves on
        clock.set(NOW.plusMinutes(5));
        NsuCaptureService.CycleResult second = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(second.cursorTo()).isEqualTo(5);
        assertThat(documentsOf(company1)).isEqualTo(4);
        assertThat(stream().warningCode()).isEqualTo("NSU_SKIPPED");
        Map<String, Object> stats = stats();
        assertThat(((Number) stats.get("parse_errors")).intValue()).isEqualTo(1);
        assertThat(((Number) stats.get("stored_new")).intValue()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT failed_batch_attempts FROM capture_stream WHERE scope_id = ?", Integer.class,
                firmId.toString())).isZero();
    }

    @Test
    void anAdvanceThatDoesNotMatchUndoesTheWholeBatch() {
        CaptureStreamRepository.Stream stream = stream();
        cursorAt(5);
        streamRepository.reserve(stream.id(), "instancia-a", Instant.now(), Instant.now().plusSeconds(300));
        byte[] xml = NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 6);
        NsuRouting.Decision decision = new NsuRouting.Decision(NsuRouting.Outcome.STORE, Set.of(company1));

        // the other instance moved the cursor meanwhile: expected 4, it is 5
        assertThatThrownBy(() -> lotWriter.store(stream.id(), "instancia-a", 4L, NsuAdvance.after(6, 6, Set.of(6L), null, 0, 5),
                List.of(new NsuLotWriter.Routed(xml, decision)), DocumentSourceKey.SIEG, null, new NsuCounters(), LocalDate.now(clock),
                Instant.now(), LocalDateTime.now(clock))).isInstanceOf(NsuLotWriter.CursorConflict.class);
        assertThat(documentsOf(company1)).isZero();
        assertThat(stream().cursor()).isEqualTo(5);
        // NSU-RN-05: the file of the undone row is gone too (nothing of the client left without its row)
        assertThat(filesOf(company1)).isZero();

        // the right one stores and moves
        lotWriter.store(stream.id(), "instancia-a", 5L, NsuAdvance.after(6, 6, Set.of(6L), null, 0, 5),
                List.of(new NsuLotWriter.Routed(xml, decision)), DocumentSourceKey.SIEG, null, new NsuCounters(), LocalDate.now(clock),
                Instant.now(), LocalDateTime.now(clock));
        assertThat(documentsOf(company1)).isEqualTo(1);
        assertThat(stream().cursor()).isEqualTo(6);
        assertThat(filesOf(company1)).isEqualTo(1);
    }

    @Test
    void aWarningIsClearedByTheNextCycleThatEndsWell() {
        cursorAt(0);
        jdbc.update("UPDATE capture_stream SET warning_code = 'RATE_LIMITED' WHERE scope_id = ?", firmId.toString());
        sieg.documents.put(1L, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 1));
        sieg.last = 1;
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(stream().warningCode()).isNull();
    }

    private long filesOf(UUID company) {
        Path dir = Path.of("target/nsu-it-xml", company.toString());
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** NSU-RN-19: the instants of the stream are written and read back as the same instant (UTC), never 3 h off. */
    @Test
    void theInstantsOfTheStreamRoundTripWithoutShifting() {
        CaptureStreamRepository.Stream stream = stream();
        cursorAt(5);
        Instant success = Instant.parse("2026-11-27T13:15:30.123456Z");
        assertThat(streamRepository.reserve(stream.id(), "A", success.minusSeconds(10), success.plusSeconds(300))).isEqualTo(1);
        assertThat(streamRepository.advance(stream.id(), "A", 5L, 6, null, 0, null, success)).isEqualTo(1);

        CaptureStreamRepository.Stream read = streamRepository.findById(stream.id()).orElseThrow();
        assertThat(read.lastSuccessAt()).isEqualTo(success);
        assertThat(read.leaseUntil()).isEqualTo(success.plusSeconds(300));
        // the column holds the UTC wall time
        assertThat(jdbc.queryForObject("SELECT DATE_FORMAT(last_success_at, '%H:%i') FROM capture_stream WHERE id = ?", String.class,
                stream.id())).isEqualTo("13:15");
    }

    @Test
    void anExpiredLeaseIsTakenByTheOtherInstanceAndTheFirstOneCannotAdvance() {
        // CT-NSU-04
        CaptureStreamRepository.Stream stream = stream();
        cursorAt(5);
        Instant t0 = Instant.parse("2026-11-27T21:00:00Z");
        assertThat(streamRepository.reserve(stream.id(), "A", t0, t0.plusSeconds(300))).isEqualTo(1);
        assertThat(streamRepository.reserve(stream.id(), "B", t0.plusSeconds(60), t0.plusSeconds(360))).isZero();
        assertThat(streamRepository.reserve(stream.id(), "B", t0.plusSeconds(301), t0.plusSeconds(601))).isEqualTo(1);
        assertThat(streamRepository.advance(stream.id(), "A", 5L, 7, null, 0, null, t0.plusSeconds(302))).isZero();
        assertThat(streamRepository.advance(stream.id(), "B", 5L, 7, null, 0, null, t0.plusSeconds(302))).isEqualTo(1);
    }

    // ------------------------------------------------------------------ CT-NSU-07, 14, CA-NSU-18 (NSU-RN-11)

    @Test
    void twoInstancesNeverPassTheLimitOfTheLaneInAMinute() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 80; i++) {
                calls.add(() -> rateLimiter.tryAcquire("SIEG", CaptureLane.NSU_BATCH, firmId.toString(), 50));
            }
            int granted = 0;
            for (Future<Boolean> call : pool.invokeAll(calls)) {
                granted += call.get() ? 1 : 0;
            }
            assertThat(granted).isEqualTo(50);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void a429IsWaitedOutAndRecordedAsRateLimited() {
        cursorAt(0);
        sieg.documents.put(1L, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 1));
        sieg.last = 1;
        sieg.rateLimitedCalls.set(2);
        rateLimiter.setSleeper(millis -> { });
        try {
            NsuCaptureService.CycleResult result = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
            assertThat(result.status()).isEqualTo(NsuCaptureService.Status.DONE);
            assertThat(documentsOf(company1)).isEqualTo(1);
            assertThat(stream().warningCode()).isEqualTo("RATE_LIMITED");
        } finally {
            rateLimiter.setSleeper(Thread::sleep);
        }
    }

    // ------------------------------------------------------------------ CA-NSU-31 (NSU-RN-13), CA-NSU-14 (mode)

    @Test
    void aCompanyCreatedAfterTheNsuWasTurnedOnGetsItsFirstLoadByThePeriodMode() {
        modeService.configure(firmId, RetrievalMode.NSU, null, "it");
        assertThat(modeService.mode(firmId)).isEqualTo(NsuModeService.Mode.PARALLEL);
        String plan = jdbc.queryForObject("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firmId.toString());
        UUID newcomer = company(NsuXmls.E3, "Empresa Ficticia Nova", plan, NOW);
        cursorAt(0);
        sieg.first = 0;
        sieg.last = 0;

        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        List<Map<String, Object>> tasks = jdbc.queryForList("SELECT company_id, source, DATE_FORMAT(period_start, '%Y-%m') AS month"
                + " FROM recovery_tasks WHERE accounting_firm_id = ? AND origin = 'NEW_COMPANY' ORDER BY 3, 2", firmId.toString());
        assertThat(tasks).hasSize(4);
        assertThat(tasks).allSatisfy(task -> assertThat(task.get("company_id")).isEqualTo(newcomer.toString()));
        assertThat(tasks.stream().map(task -> task.get("month")).distinct()).containsExactly("2026-10", "2026-11");
    }

    // ------------------------------------------------------------------ B-N2-09 (N2-RN-27): measure and lock waits

    @Test
    void aCycleRecordsItsPaceAndTheEndOfTheFirstLoad() {
        cursorAt(100);
        for (int i = 0; i < 6; i++) {
            sieg.documents.put(101L + i, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 301 + i));
        }
        sieg.first = 1;
        sieg.last = 106;

        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        CaptureStreamRepository.Stream after = stream();
        assertThat(after.lastCycleNsus()).isEqualTo(6);
        assertThat(after.lastCycleMs()).isNotNull().isGreaterThanOrEqualTo(0);
        assertThat(after.firstLoadDoneAt()).as("up to date for the first time").isNotNull();

        // a cycle with nothing to do keeps the last measure
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(stream().lastCycleNsus()).isEqualTo(6);
        assertThat(stream().firstLoadDoneAt()).isEqualTo(after.firstLoadDoneAt());
        // N2-RN-42 (C5): both scheduled ticks ended up to date; N2-RN-36: no failure in a row
        assertThat(stats()).containsEntry("ticks", 2).containsEntry("ticks_up_to_date", 2);
        assertThat(stream().consecutiveFailures()).isZero();
    }

    @Test
    void failuresInARowAreCountedAndAGoodCycleZeroesThem() {
        cursorAt(100);
        sieg.first = 1;
        sieg.last = 100;
        jdbc.update("UPDATE firm_integrations SET api_key = NULL WHERE accounting_firm_id = ?", firmId.toString());
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(stream().consecutiveFailures()).isEqualTo(2);
        assertThat(stats()).containsEntry("max_consecutive_failures", 2).containsEntry("ticks", 2)
                .containsEntry("ticks_up_to_date", 0);
    }

    /**
     * The production {@code batch.failed} with {@code CannotAcquireLockException}: a period transaction that upserted the
     * SIEG/PERIOD origin of a note (the event sweep keeps its transaction across pages) holds the next-key lock of that
     * row, and the NSU's insert of the SIEG/NSU origin of the same note ('NSU' &lt; 'PERIOD' in the unique key) waits on
     * that gap. The batch is given back without STORE_FAILED and is stored on the next cycle.
     */
    @Test
    void aBatchWaitingOnARowLockOfThePeriodModeIsRetriedWithoutAFailure() throws Exception {
        byte[] xml = NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 401);
        Company company = companyRepository.findById(company1).orElseThrow();
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                ingestion.ingestCaptured(company, List.of(xml), DocumentSourceKey.SIEG, RetrievalMode.PERIOD));
        String document = jdbc.queryForObject("SELECT document_id FROM fiscal_document_sources WHERE company_id = ?"
                + " AND source = 'SIEG' AND retrieval_mode = 'PERIOD'", String.class, company1.toString());
        cursorAt(400);
        sieg.documents.put(401L, xml);
        sieg.first = 1;
        sieg.last = 401;

        NsuCaptureService.CycleResult waited;
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement upsert = holder.prepareStatement("INSERT INTO fiscal_document_sources (id, document_id,"
                    + " company_id, source, retrieval_mode, first_seen_at, last_seen_at) VALUES (?, ?, ?, 'SIEG', 'PERIOD', ?, ?)"
                    + " ON DUPLICATE KEY UPDATE last_seen_at = GREATEST(last_seen_at, ?)")) {
                Timestamp at = Timestamp.valueOf(NOW);
                upsert.setString(1, UUID.randomUUID().toString());
                upsert.setString(2, document);
                upsert.setString(3, company1.toString());
                upsert.setTimestamp(4, at);
                upsert.setTimestamp(5, at);
                upsert.setTimestamp(6, at);
                upsert.executeUpdate();
            }
            waited = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
            assertThat(waited.status()).isEqualTo(NsuCaptureService.Status.DONE);
            assertThat(waited.cursorTo()).as("the batch was given back").isEqualTo(400);
            assertThat(jdbc.queryForMap("SELECT failure_code FROM capture_stream WHERE scope_id = ?", firmId.toString()))
                    .containsEntry("failure_code", null);
            assertThat(stream().lockWaitCycles()).isEqualTo(1);
            assertThat(stream().consecutiveFailures()).isZero();

            // the 3rd cycle in a row stuck on the lock (TAXIFY_SIEG_NSU_LOCK_WAIT_CYCLES_TO_FAIL = 3) is a failure
            assertThat(captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED).status())
                    .isEqualTo(NsuCaptureService.Status.DONE);
            NsuCaptureService.CycleResult third = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
            assertThat(third.status()).isEqualTo(NsuCaptureService.Status.FAILED);
            assertThat(third.failure()).isEqualTo(CaptureStreamCode.STORE_FAILED);
            assertThat(stream().failureCode()).isEqualTo("STORE_FAILED");
            assertThat(stream().consecutiveFailures()).isEqualTo(1);
            assertThat(stats()).containsEntry("max_consecutive_failures", 1);
            holder.rollback();
        }

        NsuCaptureService.CycleResult next = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(next.cursorTo()).isEqualTo(401);
        assertThat(stream().lockWaitCycles()).isZero();
        assertThat(stream().consecutiveFailures()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_sources WHERE document_id = ? AND source = 'SIEG'"
                + " AND retrieval_mode = 'NSU'", Integer.class, document)).isEqualTo(1);
    }
}
