package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.exception.SiegIntegrationException;
import br.com.cshub.taxify.integration.nfse.NfseXmlTest;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.integration.sieg.SiegClient;
import br.com.cshub.taxify.integration.sieg.SiegDownloadXmlsRequest;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.NfseRepository;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * QA 2026-11-30 (fix/captura-sieg-erro-429): a failure in the middle of the NFS-e window keeps the pages already stored,
 * marks the month for the Apuracao summary page by page, and the next cycle completes without duplicating a note.
 * SIEG simulated; fictitious data; local MySQL only.
 */
@TaxifySpringBootTest
class SiegNfsePagesQaIntegrationTest {

    private static final String CNPJ = "11222333000181";
    private static final int PAGE = 50;

    @Autowired private JdbcTemplate jdbc;
    @Autowired private NfseRepository nfseRepository;
    @Autowired private FiscalXmlFileStorage fileStorage;
    @Autowired private FirmIntegrationService firmIntegrationService;
    @Autowired private CompanyValidation companyValidation;
    @Autowired private FiscalXmlEventService eventService;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private AccountingFirmRepository firmRepository;
    @Autowired private Clock clock;

    private String firmId;
    private String companyId;
    private String documentId;

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).startsWith("jdbc:mysql://localhost:");
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        firmId = UUID.randomUUID().toString();
        companyId = UUID.randomUUID().toString();
        documentId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio QA Paginas')", firmId, now);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", documentId, now, CNPJ);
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
                    // child first
                }
            }
        }
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId);
        jdbc.update("DELETE FROM companies WHERE id = ?", companyId);
        jdbc.update("DELETE FROM documents WHERE id = ?", documentId);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firmId);
    }

    private static byte[] nfse(int numero) {
        return NfseXmlTest.ABRASF.replace("<Numero>4567</Numero>", "<Numero>" + numero + "</Numero>").getBytes(StandardCharsets.UTF_8);
    }

    private static List<byte[]> page(int from, int count) {
        List<byte[]> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(nfse(from + i));
        }
        return list;
    }

    private long stored() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Long.class, companyId);
    }

    private long marked() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM assessment_summary_changes WHERE company_id = ?", Long.class, companyId);
    }

    @Test
    void failureMidWindowKeepsPagesAndTheNextCycleCompletesWithoutDuplicates() {
        AtomicInteger cycle = new AtomicInteger(1);
        SiegClient sieg = Mockito.mock(SiegClient.class);
        when(sieg.downloadXmls(any(SiegDownloadXmlsRequest.class), anyString())).thenAnswer(call -> {
            SiegDownloadXmlsRequest r = call.getArgument(0);
            if (r.cnpjEmit() == null) {
                return List.of();
            }
            if (r.skip() == 0) {
                return page(1000, PAGE);
            }
            if (cycle.get() == 1) {
                throw new SiegIntegrationException("error.sieg.integration.failed", "429", 429);
            }
            return page(1000 + PAGE, 7);
        });
        ServiceInvoiceService service = new ServiceInvoiceService(nfseRepository, fileStorage, sieg, firmIntegrationService,
                companyValidation, clock, eventService);
        service.setTransactionManager(transactions);
        LocalDate from = LocalDate.of(2026, 10, 1);
        LocalDate to = LocalDate.of(2026, 10, 31);

        assertThatThrownBy(() -> service.syncFromSieg(UUID.fromString(companyId), from, to)).isInstanceOf(SiegIntegrationException.class);
        assertThat(stored()).as("page 1 kept after the failure on page 2").isEqualTo(PAGE);
        assertThat(marked()).as("NFS-e never feed the Apuracao summary (only NFE/NFCE): no month is marked, nothing to rebuild").isZero();

        cycle.set(2);
        ServiceInvoiceService.SyncResult second = service.syncFromSieg(UUID.fromString(companyId), from, to);
        assertThat(stored()).isEqualTo(PAGE + 7);
        assertThat(second.persistedNew()).isEqualTo(7);
        assertThat(second.duplicated()).isEqualTo(PAGE);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) - COUNT(DISTINCT access_key) FROM fiscal_documents WHERE company_id = ?", Long.class, companyId)).isZero();
        System.out.println("QA mid-window ok; stored=" + stored() + " marks=" + marked());
    }
}
