package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import br.com.cshub.taxify.service.assessment.TaxAssessmentCache;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryFigures;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryRefresher;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryWatch;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA of the monthly summary of the Apuração by real HTTP (random port, java.net.http): the raw JSON body (values,
 * memória de cálculo, order) with TAXIFY_ASSESSMENT_SUMMARY_ENABLED on x off, after each kind of write (new note, event
 * cancellation, month moved, soft and hard delete), the firm and per-company routes, several months, without token (401)
 * and of another firm (404). Fictitious data only, removed at the end. Only against a local MySQL.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.assessment-summary.maintenance-enabled=false"})
class AssessmentSummaryQaHttpTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 9, 0);
    private static final String SUPPLIER = NsuXmls.OUTSIDER;
    private static final List<String> MONTHS = List.of("2025-10", "2025-12", "2026-01", "2026-06", "2026-09", "2026-10", "2026-11");

    @LocalServerPort
    private int port;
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
    private GoodsInvoiceRepository invoiceRepository;
    @Autowired
    private MonthlySummaryFigures figures;
    @Autowired
    private MonthlySummaryRefresher refresher;
    @Autowired
    private MonthlySummaryWatch watch;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private final HttpClient http = HttpClient.newHttpClient();
    private ReformItSupport it;
    private String token;
    private String otherToken;
    private String retailer;
    private String wholesaler;
    private String outsider;
    private String retailerCnpj;
    private int number = 100;

    @BeforeEach
    void scenario() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "it.asqa");
        it.assumeLocalDatabase();
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).startsWith("jdbc:mysql://localhost:");
        System.out.println("QA jdbc=" + url.replaceAll("\\?.*", ""));
        String firm = it.firm("Escritorio QA Resumo", "ACTIVE");
        String otherFirm = it.firm("Escritorio QA Vizinho", "ACTIVE");
        String admin = "it.asqa" + UUID.randomUUID().toString().substring(0, 8);
        String otherAdmin = "it.asqo" + UUID.randomUUID().toString().substring(0, 8);
        it.user(firm, admin, "ADMIN", null);
        it.user(otherFirm, otherAdmin, "ADMIN", null);
        token = it.token(admin);
        otherToken = it.token(otherAdmin);
        int root = 50_000_000 + (int) (Math.random() * 9_000_000);
        retailerCnpj = ReformItSupport.cnpj(String.format("%08d", root), "0001");
        String wholesalerCnpj = ReformItSupport.cnpj(String.format("%08d", root + 1), "0001");
        String outsiderCnpj = ReformItSupport.cnpj(String.format("%08d", root + 2), "0001");
        retailer = it.company(firm, "Varejo QA Ficticio Ltda", retailerCnpj, "SIMPLES_NACIONAL");
        wholesaler = it.company(firm, "Atacado QA Ficticio Ltda", wholesalerCnpj, "LUCRO_PRESUMIDO");
        outsider = it.company(otherFirm, "Vizinho QA Ficticio Ltda", outsiderCnpj, "SIMPLES_NACIONAL");
        jdbc.update("UPDATE companies SET opening_date = ? WHERE id = ?", java.sql.Date.valueOf("2019-04-01"), wholesaler);
        for (YearMonth m = YearMonth.of(2025, 9); !m.isAfter(YearMonth.of(2026, 11)); m = m.plusMonths(1)) {
            int k = m.getMonthValue();
            boolean reform = m.getYear() == 2026;
            ingestion.importManual(retailer, note("55", retailerCnpj, SUPPLIER, m, 3, List.of(item("5102", 100.10 + k, reform), item("5405", 50.05 * k, false))));
            ingestion.importManual(retailer, note("65", retailerCnpj, null, m, 9, List.of(item("5102", 30.33 + k, reform))));
            ingestion.importManual(retailer, note("55", SUPPLIER, retailerCnpj, m, 5, List.of(item("1102", 70.07 * k, reform), item("1202", 10.01, false))));
            ingestion.importManual(wholesaler, note("55", wholesalerCnpj, SUPPLIER, m, 11, List.of(item("6102", 900.90 + k, reform), item("5933", 12.12, false))));
            ingestion.importManual(outsider, note("55", outsiderCnpj, SUPPLIER, m, 13, List.of(item("5102", 55.55, false))));
        }
    }

    @AfterEach
    void cleanup() {
        ReflectionTestUtils.setField(figures, "enabled", true);
        if (it == null) {
            return;
        }
        for (String company : java.util.Arrays.asList(retailer, wholesaler, outsider)) {
            if (company == null) {
                continue;
            }
            jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", company);
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", company);
            for (int pass = 0; pass < 3; pass++) {
                for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE"
                        + " table_schema = DATABASE() AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                    try {
                        jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", company);
                    } catch (DataAccessException ignored) {
                        // child table first
                    }
                }
            }
        }
        it.removeAll();
    }

    @Test
    void sameJsonWithFlagOnAndOffAfterEveryWriteAndIsolation() throws Exception {
        assertThat(get("/fiscal/apuracao?month=2026-10", null).statusCode()).isEqualTo(401);
        assertThat(get("/fiscal/apuracao/" + retailer + "?month=2026-10", null).statusCode()).isEqualTo(401);
        assertThat(get("/fiscal/apuracao/" + retailer + "?month=2026-10", otherToken).statusCode()).isEqualTo(404);
        assertThat(get("/fiscal/apuracao/" + wholesaler + "?month=2026-10", otherToken).statusCode()).isEqualTo(404);

        watch.verifyNow();
        assertThat(watch.verified()).as("summary readable (otherwise on == off trivially)").isTrue();
        compare("initial/unbuilt");
        for (String c : List.of(retailer, wholesaler, outsider)) {
            assertThat(refresher.refresh(UUID.fromString(c), true)).isEqualTo(MonthlySummaryRefresher.Outcome.CURRENT);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assessment_summary_companies WHERE company_id IN (?, ?, ?)", Integer.class,
                retailer, wholesaler, outsider)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assessment_month_cfop_totals WHERE company_id = ?", Integer.class, retailer)).isPositive();
        compare("built");

        ingestion.importManual(retailer, note("55", retailerCnpj, SUPPLIER, YearMonth.of(2026, 8), 20, List.of(item("5102", 1234.56, true))));
        compare("new note (late)");
        String key = jdbc.queryForObject("SELECT access_key FROM fiscal_documents WHERE company_id = ? AND DATE(issue_date) = '2026-11-03'"
                + " AND direction = 'OUTBOUND' AND model = '55' LIMIT 1", String.class, retailer);
        ingestion.importManual(retailer, NsuXmls.cancellation(key, retailerCnpj, "2026-11-05T10:00:00-03:00"));
        compare("canceled by event");
        String moved = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND DATE(issue_date) = '2026-01-03'"
                + " AND deleted = 0 ORDER BY number LIMIT 1", String.class, retailer);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(s -> invoiceRepository.findById(UUID.fromString(moved)).orElseThrow()
                .setIssueDate(LocalDateTime.of(2026, 10, 20, 10, 0)));
        compare("month of issue changed");
        String gone = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND DATE(issue_date) = '2026-06-05'"
                + " AND deleted = 0 ORDER BY number LIMIT 1", String.class, retailer);
        tx.executeWithoutResult(s -> invoiceRepository.findById(UUID.fromString(gone)).orElseThrow().setDeleted(true));
        compare("soft deleted");
        String hard = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND DATE(issue_date) = '2026-09-11'"
                + " AND deleted = 0 ORDER BY number LIMIT 1", String.class, wholesaler);
        jdbc.update("DELETE FROM fiscal_document_sources WHERE document_id = ?", hard);
        tx.executeWithoutResult(s -> invoiceRepository.delete(invoiceRepository.findById(UUID.fromString(hard)).orElseThrow()));
        compare("hard deleted");

        ReflectionTestUtils.setField(figures, "enabled", true);
        cache.evictAll();
        String body = get("/fiscal/apuracao?month=2026-10", otherToken).body();
        assertThat(body).contains(outsider).doesNotContain(retailer).doesNotContain(wholesaler);
    }

    /** Raw bodies of the firm and per company routes, several months: summary on == summary off, byte by byte. */
    private void compare(String moment) throws Exception {
        int compared = 0;
        for (String month : MONTHS) {
            for (String path : List.of("/fiscal/apuracao?month=" + month, "/fiscal/apuracao/" + retailer + "?month=" + month,
                    "/fiscal/apuracao/" + wholesaler + "?month=" + month)) {
                ReflectionTestUtils.setField(figures, "enabled", false);
                cache.evictAll();
                HttpResponse<String> off = get(path, token);
                ReflectionTestUtils.setField(figures, "enabled", true);
                cache.evictAll();
                HttpResponse<String> on = get(path, token);
                assertThat(off.statusCode()).as(moment + " " + path).isEqualTo(200);
                assertThat(on.body()).as(moment + " " + path).isEqualTo(off.body());
                compared++;
            }
        }
        System.out.println("QA compared[" + moment + "]=" + compared + " pendingChanges="
                + jdbc.queryForObject("SELECT COUNT(*) FROM assessment_summary_changes WHERE company_id IN (?, ?)", Integer.class, retailer, wholesaler));
    }

    private HttpResponse<String> get(String path, String bearer) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service" + ReformItSupport.BASE + path));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return http.send(b.GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private record Item(String cfop, String value, boolean ibsCbs) {
    }

    private static Item item(String cfop, double value, boolean ibsCbs) {
        return new Item(cfop, new BigDecimal(value).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(), ibsCbs);
    }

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
