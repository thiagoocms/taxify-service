package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryWatch;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.enumerated.ReviewStatus;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import br.com.cshub.taxify.service.assessment.AssessmentFigures;
import br.com.cshub.taxify.service.assessment.LiveAssessmentFigures;
import br.com.cshub.taxify.service.assessment.TaxAssessmentCache;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryFigures;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryMaintenance;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryRefresher;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The monthly summary of the Apuração against the notes themselves, on the local MySQL: the same answer (in cents and in
 * the memória de cálculo) before and after the summary is built, for the firm and for each company, over several months
 * - and still the same after notes arrive late, are canceled, captured, moved to another month, changed, soft and hard
 * deleted. Also: a write rolled back leaves no change behind, two rebuilds of the same company at once, the drift found
 * by the nightly reconciliation, and the isolation by firm. Fictitious CNPJs and data only.
 */
@TaxifySpringBootTest
class AssessmentMonthlySummaryIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 9, 0);
    private static final String SUPPLIER = NsuXmls.OUTSIDER;
    private static final List<String> MONTHS = List.of("2025-12", "2026-01", "2026-06", "2026-10", "2026-11");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private TaxAssessmentCache cache;
    @Autowired
    private FiscalXmlIntegrationService ingestion;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private GoodsInvoiceRepository invoiceRepository;
    @Autowired
    private LiveAssessmentFigures live;
    @Autowired
    private MonthlySummaryFigures summary;
    @Autowired
    private MonthlySummaryRefresher refresher;
    @Autowired
    private MonthlySummaryMaintenance maintenance;
    @Autowired
    private MonthlySummaryWatch watch;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private ReformItSupport it;
    private TransactionTemplate transaction;
    private String firm;
    private String otherFirm;
    private String token;
    private String otherToken;
    private String retailer;
    private String wholesaler;
    private String outsider;
    private String retailerCnpj;
    private int number = 100;

    @BeforeEach
    void scenario() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "it.asum");
        it.assumeLocalDatabase();
        transaction = new TransactionTemplate(transactionManager);
        firm = it.firm("Escritorio Resumo", "ACTIVE");
        otherFirm = it.firm("Escritorio Vizinho", "ACTIVE");
        String admin = "it.asum" + UUID.randomUUID().toString().substring(0, 8);
        String otherAdmin = "it.asumo" + UUID.randomUUID().toString().substring(0, 8);
        it.user(firm, admin, "ADMIN", null);
        it.user(otherFirm, otherAdmin, "ADMIN", null);
        token = it.token(admin);
        otherToken = it.token(otherAdmin);

        int root = 40_000_000 + (int) (Math.random() * 9_000_000);
        retailerCnpj = ReformItSupport.cnpj(String.format("%08d", root), "0001");
        String wholesalerCnpj = ReformItSupport.cnpj(String.format("%08d", root + 1), "0001");
        String outsiderCnpj = ReformItSupport.cnpj(String.format("%08d", root + 2), "0001");
        // Simples without opening date (the first sale starts the activity), Presumido with one
        retailer = it.company(firm, "Varejo Resumo Ficticio Ltda", retailerCnpj, "SIMPLES_NACIONAL");
        wholesaler = it.company(firm, "Atacado Resumo Ficticio Ltda", wholesalerCnpj, "LUCRO_PRESUMIDO");
        outsider = it.company(otherFirm, "Vizinho Resumo Ficticio Ltda", outsiderCnpj, "SIMPLES_NACIONAL");
        jdbc.update("UPDATE companies SET opening_date = ? WHERE id = ?", Date.valueOf("2019-04-01"), wholesaler);

        for (YearMonth m = YearMonth.of(2025, 9); !m.isAfter(YearMonth.of(2026, 11)); m = m.plusMonths(1)) {
            int k = m.getMonthValue();
            boolean reform = m.getYear() == 2026;
            upload(retailer, note("55", retailerCnpj, SUPPLIER, m, 3, List.of(item("5102", 100.10 + k, reform), item("5405", 50.05 * k, false))));
            upload(retailer, note("65", retailerCnpj, null, m, 9, List.of(item("5102", 30.33 + k, reform))));
            upload(retailer, note("55", SUPPLIER, retailerCnpj, m, 5, List.of(item("1102", 70.07 * k, reform), item("1202", 10.01, false))));
            upload(wholesaler, note("55", wholesalerCnpj, SUPPLIER, m, 11, List.of(item("6102", 900.90 + k, reform), item("5933", 12.12, false))));
            upload(outsider, note("55", outsiderCnpj, SUPPLIER, m, 13, List.of(item("5102", 55.55, false))));
        }
        // one canceled sale of October
        upload(retailer, NsuXmls.cancellation(lastKey(retailer, "2026-10-03"), retailerCnpj, "2026-10-04T10:00:00-03:00"));
        // the check of the way up done (the context's own runs in the background)
        watch.verifyNow();
    }

    @AfterEach
    void cleanup() {
        if (it == null) {
            return;
        }
        for (String company : List.of(retailer, wholesaler, outsider)) {
            if (company == null) {
                continue;
            }
            jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?",
                    company);
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?",
                    company);
            for (int pass = 0; pass < 3; pass++) {
                for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE"
                        + " table_schema = DATABASE() AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                    try {
                        jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", company);
                    } catch (DataAccessException ignored) {
                        // a child table first - the next pass
                    }
                }
            }
        }
        it.removeAll();
    }

    @Test
    void theSameAnswerBeforeAndAfterTheSummaryAndAfterEveryKindOfWrite() throws Exception {
        assertThat(built()).as("companies created outside the application start unbuilt").isZero();
        Map<String, JsonNode> fromNotes = answers();
        assertFiguresMatch("unbuilt: read from the notes");

        build();
        assertThat(built()).isEqualTo(3);
        assertThat(pendingChanges()).isZero();
        Map<String, JsonNode> fromSummary = answers();
        assertThat(fromSummary).as("the summary answers exactly what the notes did").isEqualTo(fromNotes);
        assertFiguresMatch("built");

        // a note arriving late (August/2026 falls in the RBT12 of every month asked) - the upload port
        upload(retailer, note("55", retailerCnpj, SUPPLIER, YearMonth.of(2026, 8), 20, List.of(item("5102", 1234.56, true))));
        assertThat(pendingChanges()).isPositive();
        Map<String, JsonNode> afterLate = answers();
        assertThat(afterLate.get("company-" + retailer + "-2026-10")).isNotEqualTo(fromSummary.get("company-" + retailer + "-2026-10"));
        assertThat(pendingChanges()).as("the request applied the change before answering").isZero();
        assertFiguresMatch("late note");

        // the cancellation event of a note of November
        upload(retailer, NsuXmls.cancellation(lastKey(retailer, "2026-11-03"), retailerCnpj, "2026-11-05T10:00:00-03:00"));
        assertFiguresMatch("canceled");

        // the capture port (SIEG/NSU), an NFC-e of June
        Company company = companyRepository.findById(UUID.fromString(retailer)).orElseThrow();
        transaction.executeWithoutResult(status -> ingestion.ingestCaptured(company,
                List.of(note("65", retailerCnpj, null, YearMonth.of(2026, 6), 21, List.of(item("5102", 77.70, true)))),
                DocumentSourceKey.SIEG, RetrievalMode.NSU));
        assertFiguresMatch("captured");

        // a note moved from January to October (both months change), an item changed, one soft and one hard deleted
        String moved = noteId(retailer, "2026-01-03");
        transaction.executeWithoutResult(status -> invoiceRepository.findById(UUID.fromString(moved)).orElseThrow()
                .setIssueDate(LocalDateTime.of(2026, 10, 20, 10, 0)));
        assertFiguresMatch("moved");
        String changed = noteId(wholesaler, "2026-10-11");
        transaction.executeWithoutResult(status -> {
            GoodsInvoice invoice = invoiceRepository.findById(UUID.fromString(changed)).orElseThrow();
            FiscalDocumentItem first = invoice.getItems().getFirst();
            first.setTotalAmount(first.getTotalAmount().add(new BigDecimal("0.01")));
        });
        assertFiguresMatch("item changed");
        String softDeleted = noteId(retailer, "2026-06-05");
        transaction.executeWithoutResult(status -> invoiceRepository.findById(UUID.fromString(softDeleted)).orElseThrow().setDeleted(true));
        assertFiguresMatch("soft deleted");
        String hardDeleted = noteId(wholesaler, "2026-09-11");
        jdbc.update("DELETE FROM fiscal_document_sources WHERE document_id = ?", hardDeleted);
        transaction.executeWithoutResult(status -> invoiceRepository.delete(invoiceRepository.findById(UUID.fromString(hardDeleted)).orElseThrow()));
        assertFiguresMatch("hard deleted");
        // a purchase reviewed leaves the closing checklist
        String reviewed = noteId(retailer, "2026-10-05");
        transaction.executeWithoutResult(status -> invoiceRepository.findById(UUID.fromString(reviewed)).orElseThrow()
                .review(ReviewStatus.REVIEWED, "it", null, NOW));
        assertFiguresMatch("reviewed");

        // the HTTP answers after all of it: the same from the summary as from the notes
        Map<String, JsonNode> summaryAnswers = answers();
        jdbc.update("DELETE FROM assessment_summary_companies WHERE company_id IN (?, ?, ?)", retailer, wholesaler, outsider);
        assertThat(answers()).as("unbuilt again: read from the notes").isEqualTo(summaryAnswers);
    }

    @Test
    void aWriteRolledBackLeavesNoChangeAndAnUntrackedWriteIsFoundByTheReconciliation() throws Exception {
        build();
        String note = noteId(retailer, "2026-10-03");
        transaction.executeWithoutResult(status -> {
            invoiceRepository.findById(UUID.fromString(note)).orElseThrow().setDeleted(true);
            invoiceRepository.flush();
            status.setRollbackOnly();
        });
        assertThat(pendingChanges()).isZero();

        // one session, two transactions (open-in-view): the rolled back one leaves nothing, the next one records its change
        EntityManager session = entityManagerFactory.createEntityManager();
        try {
            session.getTransaction().begin();
            session.find(GoodsInvoice.class, UUID.fromString(note)).setDeleted(true);
            session.flush();
            session.getTransaction().rollback();
            session.clear();
            assertThat(pendingChanges()).isZero();
            session.getTransaction().begin();
            session.find(GoodsInvoice.class, UUID.fromString(noteId(retailer, "2026-08-03")))
                    .setIssueDate(LocalDateTime.of(2026, 8, 4, 10, 0));
            session.getTransaction().commit();
        } finally {
            session.close();
        }
        assertThat(pendingChanges()).isEqualTo(1);
        assertFiguresMatch("second transaction of the session");

        // SQL by hand, bypassing the tracking: the summary doesn't see it until the nightly check
        YearMonth current = YearMonth.now(ClockConfig.RECIFE);
        upload(retailer, note("55", retailerCnpj, SUPPLIER, current, 2, List.of(item("5102", 321.09, false))));
        AssessmentFigures.Request request = requestOf(current);
        AssessmentFigures before = summary.load(request);
        assertThat(before).isEqualTo(transaction.execute(status -> live.load(request)));
        jdbc.update("UPDATE fiscal_documents SET deleted = 1 WHERE company_id = ? AND DATE(issue_date) = ?", retailer,
                current.atDay(2).toString());
        assertThat(summary.load(request)).as("untracked: not seen yet").isEqualTo(before)
                .isNotEqualTo(transaction.execute(status -> live.load(request)));
        assertThat(maintenance.reconcileNow()).as("drift found").isPositive();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assessment_summary_changes WHERE company_id IN (?, ?)",
                Integer.class, wholesaler, outsider)).as("no false drift").isZero();
        assertThat(summary.load(request)).isEqualTo(transaction.execute(status -> live.load(request)));
        assertFiguresMatch("reconciled");
    }

    @Test
    void notesWrittenByAVersionWithoutTheTrackingAreCaughtOnTheWayUp() throws Exception {
        build();
        watch.verifyNow();
        maintenance.applyPendingNow();
        assertThat(pendingChanges()).isZero();
        Map<String, JsonNode> fromSummary = answers();
        AssessmentFigures.Request request = requestOf(YearMonth.of(2026, 10));
        // an older image after a rollback: a note canceled and a new one stored, no month recorded
        jdbc.update("UPDATE fiscal_documents SET status = 'CANCELED', last_modified_date = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now()), noteId(retailer, "2026-08-03"));
        jdbc.update("UPDATE fiscal_documents SET company_id = company_id, last_modified_date = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now()), noteId(wholesaler, "2026-10-11"));
        jdbc.update("UPDATE fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id"
                + " SET i.total_amount = i.total_amount + 1000 WHERE d.id = ?", noteId(wholesaler, "2026-10-11"));
        assertThat(answers()).as("the summary alone doesn't see them").isEqualTo(fromSummary);
        assertThat(summary.load(request)).isNotEqualTo(transaction.execute(status -> live.load(request)));

        // the new version comes up again
        assertThat(watch.verifyNow()).isGreaterThanOrEqualTo(2);
        assertFiguresMatch("after the check, before the rebuild (read from the notes)");
        maintenance.applyPendingNow();
        assertThat(pendingChanges()).isZero();
        assertFiguresMatch("rebuilt");
        Map<String, JsonNode> rebuilt = answers();
        jdbc.update("DELETE FROM assessment_summary_companies WHERE company_id IN (?, ?, ?)", retailer, wholesaler, outsider);
        assertThat(answers()).as("the same as read from the notes").isEqualTo(rebuilt);
    }

    @Test
    void twoRebuildsOfTheSameCompanyAtOnceAndTheRebuildTransaction() throws Exception {
        build();
        upload(retailer, note("55", retailerCnpj, SUPPLIER, YearMonth.of(2026, 3), 30, List.of(item("5102", 10.00, false))));
        jdbc.update("INSERT INTO assessment_summary_changes (company_id, period, created_at) VALUES (?, '1000-01-01', ?)",
                retailer, Timestamp.valueOf(NOW));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MonthlySummaryRefresher.Outcome>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> refresher.refresh(UUID.fromString(retailer), true)));
            }
            for (Future<MonthlySummaryRefresher.Outcome> result : results) {
                assertThat(result.get()).isEqualTo(MonthlySummaryRefresher.Outcome.CURRENT);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(pendingChanges()).isZero();
        assertFiguresMatch("concurrent rebuilds");

        // the rebuild's JDBC runs on the transaction's connection, in READ COMMITTED, and the named lock goes with it
        TransactionTemplate readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        String isolation = readCommitted.execute(status -> jdbc.queryForObject("SELECT @@transaction_isolation", String.class));
        assertThat(isolation).isEqualTo("READ-COMMITTED");
    }

    @Test
    void anotherFirmNeverSeesTheCompaniesNorTheirSummary() throws Exception {
        build();
        assertThat(it.call(get(ReformItSupport.BASE + "/fiscal/apuracao/" + retailer + "?month=2026-10"), otherToken)
                .getResponse().getStatus()).isEqualTo(404);
        cache.evictAll();
        JsonNode firmRows = it.ok(get(ReformItSupport.BASE + "/fiscal/apuracao?month=2026-10"), otherToken);
        List<String> ids = new ArrayList<>();
        firmRows.forEach(row -> ids.add(row.get("companyId").asText()));
        assertThat(ids).containsExactly(outsider);
        assertThat(maintenance.applyPendingNow()).isGreaterThanOrEqualTo(0);
    }

    // ------------------------------------------------------------------ helpers

    private AssessmentFigures.Request requestOf(YearMonth month) {
        List<UUID> ids = List.of(UUID.fromString(retailer), UUID.fromString(wholesaler), UUID.fromString(outsider));
        return new AssessmentFigures.Request(ids, month.minusMonths(12), month, ids, false);
    }

    private void build() {
        for (String company : List.of(retailer, wholesaler, outsider)) {
            assertThat(refresher.refresh(UUID.fromString(company), true)).isEqualTo(MonthlySummaryRefresher.Outcome.CURRENT);
        }
    }

    /** The answers of the firm and of each company of the firm, for every month, with the in-memory cache emptied. */
    private Map<String, JsonNode> answers() throws Exception {
        Map<String, JsonNode> answers = new LinkedHashMap<>();
        for (String month : MONTHS) {
            cache.evictAll();
            answers.put("firm-" + month, it.ok(get(ReformItSupport.BASE + "/fiscal/apuracao?month=" + month), token));
            for (String company : List.of(retailer, wholesaler)) {
                answers.put("company-" + company + "-" + month,
                        it.ok(get(ReformItSupport.BASE + "/fiscal/apuracao/" + company + "?month=" + month), token));
            }
        }
        return answers;
    }

    /** The figures of the summary (pending changes applied) equal the ones of the notes, value by value and scale by scale. */
    private void assertFiguresMatch(String moment) {
        List<UUID> ids = List.of(UUID.fromString(retailer), UUID.fromString(wholesaler), UUID.fromString(outsider));
        for (String month : MONTHS) {
            YearMonth m = YearMonth.parse(month);
            for (AssessmentFigures.Request request : List.of(
                    new AssessmentFigures.Request(ids, m.minusMonths(12), m, ids, false),
                    new AssessmentFigures.Request(List.of(ids.getFirst()), m.minusMonths(12), m, List.of(ids.getFirst()), false),
                    new AssessmentFigures.Request(ids, m.minusMonths(23), m, ids, true))) {
                AssessmentFigures expected = transaction.execute(status -> live.load(request));
                assertThat(summary.load(request)).as(moment + " " + month).isEqualTo(expected);
            }
            Map<UUID, Long> pending = transaction.execute(status -> live.pendingReviews(ids, m));
            assertThat(summary.pendingReviews(ids, m)).as(moment + " pending reviews " + month).isEqualTo(pending);
        }
    }

    private int built() {
        return count("SELECT COUNT(*) FROM assessment_summary_companies WHERE company_id IN (?, ?, ?)");
    }

    private int pendingChanges() {
        return count("SELECT COUNT(*) FROM assessment_summary_changes WHERE company_id IN (?, ?, ?)");
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class, retailer, wholesaler, outsider);
        return value == null ? 0 : value;
    }

    private String noteId(String company, String day) {
        return jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND DATE(issue_date) = ? AND deleted = 0"
                + " ORDER BY number LIMIT 1", String.class, company, day);
    }

    private String lastKey(String company, String day) {
        return jdbc.queryForObject("SELECT access_key FROM fiscal_documents WHERE company_id = ? AND DATE(issue_date) = ?"
                + " AND direction = 'OUTBOUND' AND model = '55' LIMIT 1", String.class, company, day);
    }

    private void upload(String company, byte[] xml) {
        ingestion.importManual(company, xml);
    }

    private record Item(String cfop, String value, boolean ibsCbs) {
    }

    private static Item item(String cfop, double value, boolean ibsCbs) {
        return new Item(cfop, new BigDecimal(value).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(), ibsCbs);
    }

    /** An authorized NF-e (55) or NFC-e (65) issued on {@code day} of the month, with these items. */
    private byte[] note(String model, String issuer, String recipient, YearMonth month, int day, List<Item> items) {
        int n = ++number;
        String yymm = String.format("%02d%02d", month.getYear() % 100, month.getMonthValue());
        String key = NsuXmls.key(issuer, yymm, model, n);
        String dhEmi = month.atDay(day) + "T10:00:00-03:00";
        StringBuilder det = new StringBuilder();
        BigDecimal total = BigDecimal.ZERO;
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            total = total.add(new BigDecimal(item.value()));
            det.append("<det nItem=\"").append(i + 1).append("\"><prod><cProd>P").append(i + 1)
                    .append("</cProd><xProd>PRODUTO FICTICIO</xProd><NCM>61091000</NCM><CFOP>").append(item.cfop())
                    .append("</CFOP><uCom>UN</uCom><qCom>1.0000</qCom><vUnCom>").append(item.value()).append("</vUnCom><vProd>")
                    .append(item.value()).append("</vProd></prod><imposto><ICMS><ICMSSN102><orig>0</orig><CSOSN>102</CSOSN>"
                            + "</ICMSSN102></ICMS>");
            if (item.ibsCbs()) {
                det.append("<IBSCBS><CST>000</CST><cClassTrib>000001</cClassTrib><gIBSCBS><vBC>").append(item.value())
                        .append("</vBC><gIBSUF><pIBSUF>0.1000</pIBSUF><vIBSUF>0.07</vIBSUF></gIBSUF>")
                        .append("<gIBSMun><pIBSMun>0.0000</pIBSMun><vIBSMun>0.03</vIBSMun></gIBSMun>")
                        .append(i % 2 == 0 ? "<vIBS>0.10</vIBS>" : "")
                        .append("<gCBS><pCBS>0.9000</pCBS><vCBS>0.91</vCBS></gCBS></gIBSCBS></IBSCBS>");
            }
            det.append("</imposto></det>");
        }
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\"><NFe><infNFe Id=\"NFe" + key + "\" versao=\"4.00\">"
                + "<ide><cUF>26</cUF><natOp>VENDA</natOp><mod>" + model + "</mod><serie>1</serie><nNF>" + n + "</nNF>"
                + "<dhEmi>" + dhEmi + "</dhEmi><tpNF>1</tpNF></ide>"
                + "<emit><CNPJ>" + issuer + "</CNPJ><xNome>EMITENTE FICTICIO</xNome><enderEmit><cMun>2611606</cMun><UF>PE</UF></enderEmit>"
                + "<IE>123</IE><CRT>1</CRT></emit>"
                + (recipient == null ? "" : "<dest><CNPJ>" + recipient + "</CNPJ><xNome>DESTINATARIO FICTICIO</xNome>"
                + "<enderDest><cMun>2611606</cMun><UF>PE</UF></enderDest></dest>")
                + det
                + "<total><ICMSTot><vProd>" + total.toPlainString() + "</vProd><vNF>" + total.toPlainString() + "</vNF></ICMSTot></total>"
                + "</infNFe></NFe><protNFe><infProt><chNFe>" + key + "</chNFe><dhRecbto>" + dhEmi + "</dhRecbto>"
                + "<cStat>100</cStat></infProt></protNFe></nfeProc>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }
}
