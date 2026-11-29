package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.domain.capture.nsu.NsuAdvance;
import br.com.cshub.taxify.domain.capture.nsu.NsuCounters;
import br.com.cshub.taxify.domain.capture.nsu.ReadFailure;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelopeReader;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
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
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * B-N2-03 against the local MySQL with a fake SIEG: CA-N2-21 to 23 (CT-N2-24, 26, 27, 28, 29): the read failures of a
 * lot, undone with the lot, tried again by the cycle, closed by the list of unsupported types and by the provider's
 * window, and the platform's list, summary and reprocess request. Fictitious data only.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "taxify.sieg-nsu.start-margin-min=5",
        "taxify.sieg-nsu.unsupported-roots=rootIgnored", "fiscal-xml.sync.storage-path=target/nsu-rf-xml",
        "taxify.cte.link-enabled=false", "taxify.cte.reparse-enabled=false"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NsuReadFailureIntegrationTest {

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
    private NsuReadFailureService failureService;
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
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio Falhas Ficticio')",
                firmId.toString(), now);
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
        integration.setApiKey("chave-sieg-ficticia-falhas");
        firmIntegrationService.save(integration);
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
                } catch (DataAccessException ignored) {
                    // a child table first - the next pass
                }
            }
        }
        String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, id);
        jdbc.update("DELETE FROM companies WHERE id = ?", id);
        jdbc.update("DELETE FROM documents WHERE id = ?", document);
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

    private List<Map<String, Object>> failures() {
        return jdbc.queryForList("SELECT * FROM capture_read_failures WHERE stream_id = ? ORDER BY nsu, detected_at", stream().id());
    }

    private Map<String, Object> stats() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM capture_stream_daily_stats WHERE stream_id = ?", stream().id());
        return rows.isEmpty() ? Map.of() : rows.getFirst();
    }

    private int documentsOf(UUID company) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, company.toString());
    }

    /** A procEvento of another system without {@code chNFe}/{@code chCTe} (CT-N2-24). */
    private static byte[] eventWithoutKey(String root) {
        return ("<" + root + " xmlns=\"http://www.portalfiscal.inf.br/nfe\"><evento><infEvento Id=\"ID1\"><dhEvento>2026-11-20T10:00:00-03:00"
                + "</dhEvento></infEvento></evento></" + root + ">").getBytes(StandardCharsets.UTF_8);
    }

    private void fiftyWithOneBroken(String root, long brokenNsu) {
        for (long nsu = 1; nsu <= 4; nsu++) {
            sieg.documents.put(nsu, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", (int) nsu));
        }
        sieg.documents.put(brokenNsu, eventWithoutKey(root));
        sieg.last = 4;
    }

    @Test
    void anUnreadableDocumentLeavesOneRowWithOnlyTheReasonTheRootAndTheLot() {
        cursorAt(0);
        fiftyWithOneBroken("procEventoNFSe", 2);

        NsuCaptureService.CycleResult result = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(result.status()).isEqualTo(NsuCaptureService.Status.DONE);
        assertThat(documentsOf(company1)).isEqualTo(3);
        List<Map<String, Object>> rows = failures();
        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.getFirst();
        assertThat(row).containsEntry("reason", "EVENT_WITHOUT_KEY").containsEntry("root_element", "procEventoNFSe")
                .containsEntry("status", "PENDING").containsEntry("lot_from", 1L).containsEntry("lot_to", 4L)
                .containsEntry("attempts", 0).containsEntry("reader_version", 1);
        assertThat(row.get("nsu")).isNull();
        assertThat(((Number) stats().get("parse_errors")).intValue()).isEqualTo(1);
    }

    @Test
    void aLotUndoneByACursorConflictLeavesNoRowAndTheRedoneOneLeavesJustOne() {
        CaptureStreamRepository.Stream stream = stream();
        cursorAt(5);
        streamRepository.reserve(stream.id(), "instancia-a", Instant.now(), Instant.now().plusSeconds(300));
        NsuLotWriter.Lot lot = new NsuLotWriter.Lot(6, 6, List.of(ReadFailure.of(ReadFailureReason.NOT_XML, null)));

        assertThatThrownBy(() -> lotWriter.store(stream.id(), "instancia-a", 4L, NsuAdvance.after(6, 6, Set.of(6L), null, 0, 5), List.of(),
                lot, DocumentSourceKey.SIEG, null, new NsuCounters(), LocalDate.now(clock), Instant.now(), LocalDateTime.now(clock)))
                .isInstanceOf(NsuLotWriter.CursorConflict.class);
        assertThat(failures()).isEmpty();

        lotWriter.store(stream.id(), "instancia-a", 5L, NsuAdvance.after(6, 6, Set.of(6L), null, 0, 5), List.of(), lot,
                DocumentSourceKey.SIEG, null, new NsuCounters(), LocalDate.now(clock), Instant.now(), LocalDateTime.now(clock));
        assertThat(failures()).hasSize(1);
    }

    @Test
    void reprocessingALotRowAsksEveryNsuOneByOneAndTheOneStillBrokenBecomesARowOfItsOwn() {
        cursorAt(0);
        fiftyWithOneBroken("procEventoNFSe", 2);
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(failures()).hasSize(1);
        sieg.singleCalls.set(0);

        NsuDTOs.ReadFailureReprocessQueued queued = failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(firmId, null));
        assertThat(queued.queued()).isEqualTo(1);
        clock.set(NOW.plusMinutes(5));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(sieg.singleCalls.get()).isEqualTo(4); // one call per NSU of the lot
        List<Map<String, Object>> rows = failures();
        assertThat(rows).hasSize(2);
        assertThat(rows).filteredOn(row -> "RESOLVED".equals(row.get("status"))).hasSize(1);
        Map<String, Object> still = rows.stream().filter(row -> "STILL_FAILING".equals(row.get("status"))).findFirst().orElseThrow();
        assertThat(still).containsEntry("nsu", 2L).containsEntry("reason", "EVENT_WITHOUT_KEY");
        assertThat(documentsOf(company1)).isEqualTo(3); // what already existed counted as duplicated, nothing twice
        assertThat(((Number) stats().get("duplicated")).intValue()).isEqualTo(3);
        assertThat(stream().cursor()).isEqualTo(4); // the reprocess never moves the cursor

        // fixed at the provider's side / reader: asked again for the NSU row only
        sieg.documents.put(2L, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 2));
        sieg.singleCalls.set(0);
        assertThat(failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(firmId, List.of(still.get("id").toString())))
                .queued()).isEqualTo(1);
        clock.set(NOW.plusMinutes(10));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isEqualTo(1);
        assertThat(failures()).extracting(row -> row.get("status")).containsOnly("RESOLVED");
        assertThat(documentsOf(company1)).isEqualTo(4);
        // N2-RN-42: only the NSU row that was really resolved counts (the lot row that only spawned it did not)
        assertThat(((Number) stats().get("read_failures_resolved")).intValue()).isEqualTo(1);
    }

    @Test
    void aLotWithTwoBrokenDocumentsIsAskedForOnceAndItsRowsCloseTogether() {
        cursorAt(0);
        fiftyWithOneBroken("procEventoNFSe", 2);
        sieg.documents.put(3L, eventWithoutKey("procEventoNFSe"));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(failures()).hasSize(2); // two rows of the same lot, no NSU known
        sieg.singleCalls.set(0);

        assertThat(failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(firmId, null)).queued()).isEqualTo(2);
        clock.set(NOW.plusMinutes(5));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(sieg.singleCalls.get()).isEqualTo(4); // the lot once, not once per row
        List<Map<String, Object>> rows = failures();
        assertThat(rows).hasSize(4); // the two lot rows (closed) and one row per NSU still broken, not N x N
        assertThat(rows).filteredOn(row -> "RESOLVED".equals(row.get("status"))).hasSize(2);
        assertThat(rows).filteredOn(row -> "STILL_FAILING".equals(row.get("status"))).extracting(row -> row.get("nsu"))
                .containsExactlyInAnyOrder(2L, 3L);

        // a second request finds only the two NSU rows: one call each
        sieg.singleCalls.set(0);
        assertThat(failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(firmId, null)).queued()).isEqualTo(2);
        clock.set(NOW.plusMinutes(10));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isEqualTo(2);
        assertThat(failures()).hasSize(4);
    }

    @Test
    void aDocumentTheIngestionRefusesAgainStaysFailingWithItsNsuAndIsNeverCountedResolved() {
        cursorAt(0);
        for (long nsu = 1; nsu <= 4; nsu++) {
            sieg.documents.put(nsu, NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", (int) nsu));
        }
        // an NFC-e whose access key has the wrong length: it matches the company, the ingestion refuses it
        String nfce = new String(NsuXmls.nfe("65", E1, null, "2026-11-10T10:00:00-03:00", 2, "5102", "50.00"), StandardCharsets.UTF_8)
                .replaceAll("Id=\"NFe\\d{44}\"", "Id=\"NFe1234\"");
        sieg.documents.put(2L, nfce.getBytes(StandardCharsets.UTF_8));
        sieg.last = 4;
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(failures()).hasSize(1);
        assertThat(failures().getFirst()).containsEntry("reason", "INGESTION_REJECTED").containsEntry("ingestion_reason", "OTHER");
        assertThat(failures().getFirst().get("nsu")).isNull();

        failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(firmId, null));
        clock.set(NOW.plusMinutes(5));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        Map<String, Object> still = failures().stream().filter(row -> "STILL_FAILING".equals(row.get("status"))).findFirst().orElseThrow();
        assertThat(still).containsEntry("nsu", 2L).containsEntry("reason", "INGESTION_REJECTED");
        assertThat(((Number) stats().get("read_failures_resolved")).intValue()).isZero();

        // the NSU row again: refused again - it stays STILL_FAILING (no new row, not resolved)
        failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(firmId, List.of(still.get("id").toString())));
        clock.set(NOW.plusMinutes(10));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(failures()).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT status FROM capture_read_failures WHERE id = ?", String.class, still.get("id")))
                .isEqualTo("STILL_FAILING");
        assertThat(jdbc.queryForObject("SELECT attempts FROM capture_read_failures WHERE id = ?", Integer.class, still.get("id")))
                .isEqualTo(2);
        assertThat(((Number) stats().get("read_failures_resolved")).intValue()).isZero();
    }

    @Test
    void anNfseEventRecordedAsNfseUnparsedWaitsForThePlatformAndItsReprocessCancelsTheNote() {
        // the rows production has: NFSE_UNPARSED, root evento, recorded by the current reader version
        cursorAt(0);
        String key = NsuXmls.nfseKey(E1, 301);
        sieg.documents.put(1L, NsuXmls.nfse(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 301));
        sieg.last = 1;
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        sieg.documents.put(2L, NsuXmls.nfseEvent("101101", key, E1, "2026-11-20T10:00:00-03:00"));
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO capture_read_failures (id, stream_id, lot_from, lot_to, nsu, reason, root_element, root_namespace,"
                + " status, attempts, reader_version, detected_at, created_by, created_date) VALUES (?, ?, 2, 2, 2, 'NFSE_UNPARSED',"
                + " 'evento', 'http://www.sped.fazenda.gov.br/nfse', 'PENDING', 0, ?, ?, 'it', ?)", id, stream().id(),
                FiscalXmlEnvelopeReader.VERSION, Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
        jdbc.update("UPDATE capture_stream SET cursor_value = 2 WHERE scope_id = ?", firmId.toString());
        sieg.last = 2;

        // the reader version did not change: no automatic reprocess, no call
        sieg.singleCalls.set(0);
        clock.set(NOW.plusMinutes(5));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM capture_read_failures WHERE id = ?", String.class, id)).isEqualTo("PENDING");

        // the platform asks for these rows: one call for the NSU, the event is read and cancels the note
        assertThat(failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(firmId, List.of(id))).queued()).isEqualTo(1);
        clock.set(NOW.plusMinutes(10));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM capture_read_failures WHERE id = ?", String.class, id)).isEqualTo("RESOLVED");
        assertThat(jdbc.queryForObject("SELECT status FROM fiscal_documents WHERE company_id = ? AND access_key = ?", String.class,
                company1.toString(), key)).isEqualTo("CANCELED");
        assertThat(failures()).hasSize(1);
    }

    @Test
    void aRootOfTheUnsupportedListCountsAsUnsupportedAndAnOldRowOfItIsIgnoredWithoutACall() {
        cursorAt(0);
        fiftyWithOneBroken("rootIgnored", 3);
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(failures()).isEmpty();
        assertThat(((Number) stats().get("unsupported_other")).intValue()).isEqualTo(1);
        assertThat(((Number) stats().get("parse_errors")).intValue()).isZero();

        // a row of an older reader of a root that is now on the list (CT-N2-28): closed by the automatic reprocess
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO capture_read_failures (id, stream_id, lot_from, lot_to, reason, root_element, status, attempts,"
                + " reader_version, detected_at, created_by, created_date) VALUES (?, ?, 1, 4, 'UNKNOWN_ROOT', 'rootIgnored',"
                + " 'PENDING', 0, 0, ?, 'it', ?)", id, stream().id(), Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
        sieg.singleCalls.set(0);
        clock.set(NOW.plusMinutes(5));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM capture_read_failures WHERE id = ?", String.class, id)).isEqualTo("IGNORED_TYPE");
    }

    @Test
    void aCteOsOfModel67CountsApartFromTheOtherUnsupportedModels() {
        cursorAt(0);
        sieg.documents.put(1L, NsuXmls.cte("67", E1, OUTSIDER, OUTSIDER, null, E1, "2026-11-12T10:00:00-03:00", 1, List.of()));
        sieg.documents.put(2L, NsuXmls.nfe("58", E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 2, "5102", "10.00"));
        sieg.last = 2;
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(((Number) stats().get("unsupported_cte_os")).intValue()).isEqualTo(1);
        assertThat(((Number) stats().get("unsupported_other")).intValue()).isEqualTo(1);
        assertThat(failures()).isEmpty();
        assertThat(documentsOf(company1)).isZero();
    }

    @Test
    void aLotThatLeftTheProvidersWindowExpiresWithoutACall() {
        cursorAt(0);
        sieg.first = 610_000;
        sieg.last = 610_000;
        cursorAt(610_000);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO capture_read_failures (id, stream_id, lot_from, lot_to, reason, status, attempts, reader_version,"
                + " detected_at, reprocess_requested_at, created_by, created_date) VALUES (?, ?, 599951, 600000, 'NOT_XML', 'PENDING', 0,"
                + " 1, ?, ?, 'it', ?)", id, stream().id(), Timestamp.valueOf(NOW), Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(sieg.singleCalls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM capture_read_failures WHERE id = ?", String.class, id)).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT closed_at IS NOT NULL FROM capture_read_failures WHERE id = ?", Boolean.class, id)).isTrue();
    }

    @Test
    void theListTheSummaryAndTheRequestOfThePlatformWork() {
        cursorAt(0);
        fiftyWithOneBroken("procEventoNFSe", 2);
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        Page<NsuDTOs.ReadFailureView> page = failureService.page(firmId, List.of("PENDING", "STILL_FAILING"), "EVENT_WITHOUT_KEY", 0, 50);
        assertThat(page.getTotalElements()).isEqualTo(1);
        NsuDTOs.ReadFailureView view = page.getContent().getFirst();
        assertThat(view.firmName()).isEqualTo("Escritorio Falhas Ficticio");
        assertThat(view.rootElement()).isEqualTo("procEventoNFSe");
        assertThat(view.status()).isEqualTo("PENDING");
        assertThat(failureService.page(firmId, List.of("RESOLVED"), null, 0, 50).getTotalElements()).isZero();
        assertThat(failureService.summary(firmId)).singleElement()
                .satisfies(row -> assertThat(row.count()).isEqualTo(1));

        assertThatThrownBy(() -> failureService.page(firmId, List.of("NOPE"), null, 0, 50)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> failureService.page(firmId, null, "NOPE", 0, 50)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> failureService.page(firmId, null, null, 0, 201)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(UUID.randomUUID(), null)))
                .isInstanceOf(ResourceNotFoundException.class);
        // an id of another stream marks nothing
        assertThat(failureService.reprocess(new NsuDTOs.ReadFailureReprocessRequest(firmId, List.of(UUID.randomUUID().toString())))
                .queued()).isZero();
    }
}
