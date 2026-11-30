package br.com.cshub.taxify.integration.sieg;

import br.com.cshub.taxify.common.IssuePeriod;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlPackageExtractor;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSide;
import br.com.cshub.taxify.integration.fiscalxml.PeriodDocumentType;
import br.com.cshub.taxify.integration.fiscalxml.PeriodDocumentsResult;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import br.com.cshub.taxify.service.SiegPeriodDocumentService;
import br.com.cshub.taxify.service.capture.CaptureCountsService;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import br.com.cshub.taxify.validation.CompanyValidation;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CT-e and NFC-e of the SIEG period mode against the local MySQL, SIEG simulated at its HTTP client (the real
 * {@link SiegClient}, its retry and the zip of baixar-xmls): one contar-xmls serves both types, a zero count downloads
 * nothing, a 429 is waited for outside any transaction and retried, the NFC-e the NSU already brought is not duplicated
 * (its origin SIEG/PERIOD is added), the CT-e is stored as a CT-e, the NF-e skip does not count the NFC-e, and the
 * monthly summary of the assessment marks the month of the NFC-e issued. Fictitious CNPJs.
 */
@TaxifySpringBootTest
class SiegPeriodDocumentIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FiscalXmlIntegrationService integrationService;
    @Autowired
    private FiscalDocumentRepository documentRepository;
    @Autowired
    private GoodsInvoiceRepository goodsInvoiceRepository;
    @Autowired
    private CaptureCountsService countsService;
    @Autowired
    private CompanyValidation companyValidation;
    @Autowired
    private FirmIntegrationService firmIntegrationService;
    @Autowired
    private AccountingFirmRepository firmRepository;
    @Autowired
    private FiscalXmlPackageExtractor packageExtractor;
    @Autowired
    private MessageService messageService;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private Clock clock;

    private final SiegFeignClient feign = Mockito.mock(SiegFeignClient.class);
    private final List<Boolean> transactionDuringWait = new ArrayList<>();
    private String firmId;
    private String companyId;
    private String documentId;
    private SiegPeriodDocumentService service;

    @BeforeEach
    void setUp() {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        firmId = UUID.randomUUID().toString();
        companyId = UUID.randomUUID().toString();
        documentId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio QA Periodo')",
                firmId, now);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')",
                documentId, now, NsuXmls.E1);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, 'Empresa Ficticia Periodo', 1)", companyId, now, firmId, documentId);
        AccountingFirm firm = firmRepository.findById(UUID.fromString(firmId)).orElseThrow();
        FirmIntegration integration = new FirmIntegration(firm, IntegrationType.SIEG);
        integration.setApiKey("chave-sieg-ficticia");
        firmIntegrationService.save(integration);

        SiegProperties.TransientRetry retry = new SiegProperties.TransientRetry();
        retry.setMaxRetries(2);
        SiegTransientRetry transientRetry = new SiegTransientRetry(retry, null, clock,
                duration -> transactionDuringWait.add(TransactionSynchronizationManager.isActualTransactionActive()));
        SiegClient client = new SiegClient(feign, packageExtractor, messageService, transientRetry);
        service = new SiegPeriodDocumentService(client, integrationService, documentRepository, countsService, companyValidation,
                firmIntegrationService, transactions, clock);
    }

    @AfterEach
    void tearDown() {
        for (String child : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                + " AND column_name = 'document_id' AND table_name <> 'fiscal_documents'", String.class)) {
            try {
                jdbc.update("DELETE c FROM `" + child + "` c JOIN fiscal_documents d ON d.id = c.document_id WHERE d.company_id = ?",
                        companyId);
            } catch (RuntimeException ignored) {
                // a table whose document_id is not a fiscal document
            }
        }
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
    void cteAndNfceAreStoredOnceWithOneCountAndA429RetriedOutsideAnyTransaction() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("taxify_test");
        LocalDate today = LocalDate.now(clock);
        LocalDate from = today.withDayOfMonth(1);
        String dhEmi = from + "T10:00:00-03:00";
        byte[] nfce1 = NsuXmls.nfe("65", NsuXmls.E1, null, dhEmi, 101, "5102", "80.00");
        byte[] nfce2 = NsuXmls.nfe("65", NsuXmls.E1, null, dhEmi, 102, "5102", "45.50");
        byte[] cte = NsuXmls.cte("57", NsuXmls.E1, NsuXmls.E2, NsuXmls.E3, "0", null, dhEmi, 201, List.of());
        UUID company = UUID.fromString(companyId);

        // the NSU already brought the first NFC-e
        new TransactionTemplate(transactions).executeWithoutResult(status -> integrationService.ingestCaptured(
                companyValidation.checkExist(company), List.of(nfce1), DocumentSourceKey.SIEG, RetrievalMode.NSU));
        jdbc.update("DELETE FROM assessment_summary_changes WHERE company_id = ?", companyId);

        when(feign.countXmls(anyString(), any())).thenReturn(new SiegCountXmlsResponse(true, null, 200,
                new SiegCountXmlsDataDTO(5, 2, 1, 0, 0), false));
        int[] nfceCalls = {0};
        List<Integer> types = new ArrayList<>();
        when(feign.downloadXmls(anyString(), any())).thenAnswer(call -> {
            SiegDownloadXmlsRequest request = call.getArgument(1);
            types.add(request.xmlType());
            if (request.xmlType() == 4 && nfceCalls[0]++ == 0) {
                return response(429, Map.<String, Collection<String>>of("Retry-After", List.of("1")), new byte[0]);
            }
            return response(200, Map.of(), NsuXmls.zip(request.xmlType() == 4 ? List.of(nfce1, nfce2) : List.of(cte)));
        });

        PeriodDocumentsResult nfce = service.sync(company, PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, from, today, null);

        assertThat(nfce.persistedNew()).as("the NFC-e the NSU brought is not new").isEqualTo(1);
        assertThat(nfce.countFailed()).isFalse();
        assertThat(transactionDuringWait).as("one wait, outside any transaction").containsExactly(false);
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ? AND document_type = 'NFCE'")).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT s.retrieval_mode FROM fiscal_document_sources s JOIN fiscal_documents d"
                        + " ON d.id = s.document_id WHERE d.company_id = ? AND d.access_key = ? AND s.source = 'SIEG'", String.class,
                companyId, NsuXmls.key(NsuXmls.E1, "2611", "65", 101)))
                .containsExactlyInAnyOrder("NSU", "PERIOD");

        // the CT-e: the count of today the NFC-e side recorded serves it, no contar-xmls of its own
        PeriodDocumentsResult cteResult = service.sync(company, PeriodDocumentType.CTE, FiscalXmlSide.ISSUED, from, today, null);
        assertThat(cteResult.persistedNew()).isEqualTo(1);
        verify(feign, times(1)).countXmls(anyString(), any());
        assertThat(count("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ? AND document_type = 'CTE'")).isEqualTo(1);

        // again: everything SIEG counts already delivered - no page asked
        assertThat(service.sync(company, PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, from, today, null).downloaded()).isFalse();
        // a zero count of the side: no call at all
        assertThat(service.sync(company, PeriodDocumentType.CTE, FiscalXmlSide.RECEIVED, from, today, 0).downloaded()).isFalse();
        assertThat(types).containsExactly(4, 4, 2);
        verify(feign, times(1)).countXmls(anyString(), any());

        // the NF-e page of the issued side does not count the NFC-e SIEG delivered by period
        assertThat(goodsInvoiceRepository.countDeliveredBy(company, true, IssuePeriod.siegStart(from),
                IssuePeriod.siegEndExclusive(today), DocumentSourceKey.SIEG, RetrievalMode.PERIOD)).isZero();
        // the bookkeeping of each type and side
        assertThat(jdbc.queryForList("SELECT CONCAT(document_type, ':', side, ':', provider_total, ':', imported_total)"
                        + " FROM capture_period_counts WHERE company_id = ? AND channel = 'SIEG' ORDER BY document_type, side",
                String.class, companyId)).containsExactly("CTE:ISSUED:1:1", "CTE:RECEIVED:0:0", "NFCE:ISSUED:2:2",
                "NFSE:ISSUED:0:0"); // CMP-RN-15: the NFS-e total of the same answer
        // the monthly summary of the assessment: the month of the NFC-e issued is marked to rebuild
        assertThat(count("SELECT COUNT(*) FROM assessment_summary_changes WHERE company_id = ? AND period = '" + from + "'"))
                .isPositive();
    }

    @Test
    void aZeroCountOfBothTypesDownloadsNothing() {
        LocalDate today = LocalDate.now(clock);
        UUID company = UUID.fromString(companyId);
        when(feign.countXmls(anyString(), any())).thenReturn(new SiegCountXmlsResponse(true, null, 200,
                new SiegCountXmlsDataDTO(3, 0, 0, 0, 0), false));

        for (PeriodDocumentType type : PeriodDocumentType.values()) {
            assertThat(service.sync(company, type, FiscalXmlSide.RECEIVED, today.withDayOfMonth(1), today, null).downloaded())
                    .isFalse();
        }

        verify(feign, times(1)).countXmls(anyString(), any());
        verify(feign, never()).downloadXmls(anyString(), any());
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class, companyId);
        return value == null ? 0 : value;
    }

    private static Response response(int status, Map<String, Collection<String>> headers, byte[] body) {
        Request request = Request.create(Request.HttpMethod.POST, "http://sieg.simulado/api/v1/baixar-xmls", Map.of(), null,
                StandardCharsets.UTF_8, null);
        return Response.builder().status(status).reason("simulado").request(request).headers(headers).body(body).build();
    }
}
