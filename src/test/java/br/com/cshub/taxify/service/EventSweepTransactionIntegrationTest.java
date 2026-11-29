package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSide;
import br.com.cshub.taxify.integration.sieg.SiegClient;
import br.com.cshub.taxify.integration.sieg.SiegDownloadXmlsRequest;
import br.com.cshub.taxify.integration.sieg.SiegProperties;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import br.com.cshub.taxify.service.capture.PeriodEventsListener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The event sweep stores one SIEG page per transaction and never holds a transaction while it waits for SIEG: the
 * SIEG/PERIOD origin of a note upserted in page 1 must not keep the next-key lock the NSU's SIEG/NSU insert of the same
 * note waits on ('NSU' &lt; 'PERIOD' in the unique key - the production CannotAcquireLockException). Fictitious data.
 */
@TaxifySpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestPropertySource(properties = {
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.connection-init-sql=SET SESSION innodb_lock_wait_timeout = 3"
})
class EventSweepTransactionIntegrationTest {

    private static final int PAGE = 50;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 27, 10, 0);

    @MockitoBean
    private SiegClient siegClient;
    @MockitoBean
    private PeriodEventsListener periodEventsListener;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FiscalXmlIntegrationService service;
    @Autowired
    private SiegProperties properties;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private AccountingFirmRepository firmRepository;
    @Autowired
    private FirmIntegrationService firmIntegrationService;

    private UUID firmId;
    private UUID companyId;

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        properties.setEventsOnlyWithRecentNotes(false);
        firmId = UUID.randomUUID();
        companyId = UUID.randomUUID();
        Timestamp now = Timestamp.valueOf(NOW.minusDays(60));
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio Varredura Ficticio')",
                firmId.toString(), now);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, now, E1);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, 'Empresa Ficticia Varredura', 1, 'PE')",
                companyId.toString(), now, firmId.toString(), document);
        AccountingFirm firm = firmRepository.findById(firmId).orElseThrow();
        FirmIntegration integration = new FirmIntegration(firm, IntegrationType.SIEG);
        integration.setApiKey("chave-sieg-ficticia-varredura");
        firmIntegrationService.save(integration);
    }

    @AfterEach
    void cleanUp() {
        if (companyId == null) {
            return;
        }
        String id = companyId.toString();
        jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", id);
        jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", id);
        jdbc.update("DELETE FROM fiscal_document_events WHERE company_id = ?", id);
        jdbc.update("DELETE FROM fiscal_document_sources WHERE company_id = ?", id);
        jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ?", id);
        for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
            jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", id);
        }
        jdbc.update("DELETE FROM companies WHERE id = ?", id);
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId.toString());
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firmId.toString());
    }

    @Test
    void aPageIsCommittedBeforeTheNextSiegRequestAndTheNsuCanInsertTheSameNote() {
        List<byte[]> first = new ArrayList<>();
        for (int i = 0; i < PAGE; i++) {
            first.add(NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 500 + i));
        }
        List<byte[]> last = List.of(NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 700));
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger nsuInsertsWhileWaiting = new AtomicInteger();
        when(siegClient.downloadXmls(any(SiegDownloadXmlsRequest.class), anyString())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                    .as("no transaction open while SIEG is called").isFalse();
            if (requests.getAndIncrement() == 0) {
                return first;
            }
            // the second request: page 1 is stored and committed; the NSU's insert of one of its notes does not wait
            String document = jdbc.queryForObject("SELECT document_id FROM fiscal_document_sources WHERE company_id = ?"
                    + " AND source = 'SIEG' AND retrieval_mode = 'PERIOD' LIMIT 1", String.class, companyId.toString());
            insertNsuOrigin(document);
            nsuInsertsWhileWaiting.incrementAndGet();
            return last;
        });

        service.refreshRecentEvents(companyId, FiscalXmlSide.ISSUED, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 27));

        assertThat(requests).hasValue(2);
        assertThat(nsuInsertsWhileWaiting).hasValue(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class,
                companyId.toString())).isEqualTo(PAGE + 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_sources WHERE company_id = ? AND source = 'SIEG'"
                + " AND retrieval_mode = 'PERIOD'", Integer.class, companyId.toString())).isEqualTo(PAGE + 1);
    }

    @Test
    void theOldEventsOfACommittedPageAreCountedEvenIfALaterPageFails() {
        List<byte[]> first = new ArrayList<>();
        for (int i = 0; i < PAGE; i++) {
            first.add(NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 900 + i));
        }
        first.add(NsuXmls.cancellation(NsuXmls.key(E1, "2611", "55", 900), E1, "2026-11-10T12:00:00-03:00"));
        AtomicInteger requests = new AtomicInteger();
        when(siegClient.downloadXmls(any(SiegDownloadXmlsRequest.class), anyString())).thenAnswer(call -> {
            if (requests.getAndIncrement() == 0) {
                return first;
            }
            throw new IllegalStateException("SIEG down");
        });

        assertThatThrownBy(() -> service.refreshRecentEvents(companyId, FiscalXmlSide.ISSUED,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 27))).isInstanceOf(IllegalStateException.class);

        verify(periodEventsListener, times(1)).oldEventsFound(firmId, 1);
    }

    @Test
    void aSweepAgainStoresNothingTwice() {
        List<byte[]> page = List.of(NsuXmls.nfe(E1, OUTSIDER, "2026-11-10T10:00:00-03:00", 800));
        when(siegClient.downloadXmls(any(SiegDownloadXmlsRequest.class), anyString())).thenReturn(page);

        service.refreshRecentEvents(companyId, FiscalXmlSide.ISSUED, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 27));
        service.refreshRecentEvents(companyId, FiscalXmlSide.ISSUED, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 27));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class,
                companyId.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_sources WHERE company_id = ?", Integer.class,
                companyId.toString())).isEqualTo(1);
    }

    private void insertNsuOrigin(String document) {
        Timestamp at = Timestamp.valueOf(NOW);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement insert = connection.prepareStatement("INSERT INTO fiscal_document_sources (id, document_id,"
                     + " company_id, source, retrieval_mode, first_seen_at, last_seen_at) VALUES (?, ?, ?, 'SIEG', 'NSU', ?, ?)")) {
            insert.setString(1, UUID.randomUUID().toString());
            insert.setString(2, document);
            insert.setString(3, companyId.toString());
            insert.setTimestamp(4, at);
            insert.setTimestamp(5, at);
            insert.executeUpdate();
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
