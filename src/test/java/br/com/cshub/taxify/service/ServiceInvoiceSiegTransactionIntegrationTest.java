package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.integration.nfse.NfseXmlTest;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.integration.sieg.SiegClient;
import br.com.cshub.taxify.integration.sieg.SiegDownloadXmlsRequest;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.NfseRepository;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import br.com.cshub.taxify.validation.CompanyValidation;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The NFS-e sync from SIEG holds no transaction while it talks to SIEG (review of 2026-11-30): a request - and the wait
 * of a retry after a 429 - runs with no row lock and no pooled connection held, and each page commits before the next
 * request. Proved against the local MySQL: while the second request is "on the wire", another transaction updates the
 * note the first page stored with a 1 s lock wait, and the pool has no active connection. SIEG simulated; fictitious data.
 */
@TaxifySpringBootTest
class ServiceInvoiceSiegTransactionIntegrationTest {

    private static final String CNPJ = "11222333000181";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private NfseRepository nfseRepository;
    @Autowired
    private FiscalXmlFileStorage fileStorage;
    @Autowired
    private FirmIntegrationService firmIntegrationService;
    @Autowired
    private CompanyValidation companyValidation;
    @Autowired
    private FiscalXmlEventService eventService;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private AccountingFirmRepository firmRepository;
    @Autowired
    private Clock clock;

    private String firmId;
    private String companyId;
    private String documentId;

    @BeforeEach
    void setUp() {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        firmId = UUID.randomUUID().toString();
        companyId = UUID.randomUUID().toString();
        documentId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio QA Tx')",
                firmId, now);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')",
                documentId, now, CNPJ);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, 'Empresa Ficticia QA', 1)", companyId, now, firmId, documentId);
        AccountingFirm firm = firmRepository.findById(UUID.fromString(firmId)).orElseThrow();
        FirmIntegration integration = new FirmIntegration(firm, IntegrationType.SIEG);
        integration.setApiKey("chave-sieg-ficticia");
        firmIntegrationService.save(integration);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE s FROM fiscal_document_sources s JOIN fiscal_documents d ON d.id = s.document_id WHERE d.company_id = ?", companyId);
        for (int pass = 0; pass < 3; pass++) {
            for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                    + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                try {
                    jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", companyId);
                } catch (RuntimeException ignored) {
                    // a child table first - the next pass
                }
            }
        }
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId);
        jdbc.update("DELETE FROM companies WHERE id = ?", companyId);
        jdbc.update("DELETE FROM documents WHERE id = ?", documentId);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firmId);
    }

    @Test
    void noTransactionNorConnectionIsHeldWhileSiegIsAsked() throws Exception {
        SiegClient sieg = Mockito.mock(SiegClient.class);
        AtomicReference<Boolean> transactionDuringCall = new AtomicReference<>();
        AtomicReference<Integer> activeDuringCall = new AtomicReference<>();
        AtomicReference<Integer> updatedDuringCall = new AtomicReference<>();
        when(sieg.downloadXmls(any(SiegDownloadXmlsRequest.class), anyString())).thenAnswer(call -> {
            SiegDownloadXmlsRequest request = call.getArgument(0);
            if (request.cnpjEmit() != null) {
                // first filter: one note (a short page)
                return List.of(NfseXmlTest.ABRASF.getBytes(StandardCharsets.UTF_8));
            }
            // second filter: here a retry would wait - nothing of the sync may be held
            transactionDuringCall.set(TransactionSynchronizationManager.isActualTransactionActive());
            activeDuringCall.set(((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections());
            updatedDuringCall.set(CompletableFuture.supplyAsync(this::touchTheStoredNote).get(10, TimeUnit.SECONDS));
            return List.of();
        });
        ServiceInvoiceService service = new ServiceInvoiceService(nfseRepository, fileStorage, sieg, firmIntegrationService,
                companyValidation, clock, eventService);
        service.setTransactionManager(transactions);

        ServiceInvoiceService.SyncResult result = service.syncFromSieg(UUID.fromString(companyId), LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31));

        assertThat(result.persistedNew()).isEqualTo(1);
        assertThat(transactionDuringCall.get()).isFalse();
        assertThat(activeDuringCall.get()).isZero();
        assertThat(updatedDuringCall.get()).as("the note of the first page, committed and not locked").isEqualTo(1);
    }

    /** Another transaction updates the company's note, giving up after 1 s of lock wait. */
    private int touchTheStoredNote() {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("SET SESSION innodb_lock_wait_timeout = 1");
            return statement.executeUpdate("UPDATE fiscal_documents SET last_modified_by = 'qa-concurrent' WHERE company_id = '"
                    + companyId + "'");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
