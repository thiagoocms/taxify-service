package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.common.InListChunks;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.assessment.TaxAssessmentCache;
import br.com.cshub.taxify.service.retention.RetentionCalculator;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * perf/retencoes-apuracao: the portfolio screens read the companies in slices of {@link InListChunks#SIZE} (and the
 * first sale only for companies without an opening date, the NFS-e of the retentions only when something was
 * withheld). The answer must stay the same, to the cent:
 * <ul>
 *   <li>the portfolio's assessment (230 companies, three slices) equals each company's own assessment (one company,
 *       no slicing) and the sums read straight from the tables;</li>
 *   <li>the portfolio's retentions equal the union of each company's retentions and the sums of the tables;</li>
 *   <li>the NFS-e left out by the new filter are exactly the ones that never gave a retention or an issue.</li>
 * </ul>
 */
@TaxifySpringBootTest
class AssessmentRetentionSlicesIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 20, 9, 0);
    private static final int COMPANIES = 230;
    private static final YearMonth MONTH = YearMonth.of(2026, 10);
    private static final String[] REGIMES = {"SIMPLES_NACIONAL", "LUCRO_PRESUMIDO", "LUCRO_REAL", "MEI", "SIMPLES_NACIONAL"};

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
    private RetentionCalculator retentionCalculator;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private ReformItSupport it;
    private String firm;
    private String token;
    private final List<String> companies = new ArrayList<>();

    @BeforeEach
    void scenario() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "it.slices");
        it.assumeLocalDatabase();
        firm = it.firm("Escritorio Fatias", "ACTIVE");
        String admin = "it.slices" + UUID.randomUUID().toString().substring(0, 8);
        it.user(firm, admin, "ADMIN", null);
        token = it.token(admin);
        Random random = new Random(20261129L);
        List<Object[]> documents = new ArrayList<>();
        List<Object[]> items = new ArrayList<>();
        for (int c = 0; c < COMPANIES; c++) {
            String company = it.company(firm, String.format("Fatia %03d Ltda", c), ReformItSupport.cnpj(String.format("%08d", 31_000_000 + c), "0001"),
                    REGIMES[c % REGIMES.length]);
            companies.add(company);
            // opening date: none (first sale decides), long ago, or inside the RBT12 window
            jdbc.update("UPDATE companies SET opening_date = ? WHERE id = ?",
                    c % 3 == 0 ? null : Date.valueOf(c % 3 == 1 ? "2019-05-01" : "2026-03-15"), company);
            for (int n = 0; n < 16; n++) {
                seed(company, c, n, random, documents, items);
            }
        }
        jdbc.batchUpdate("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " access_key, model, number, xml_file_path, direction, status, issue_date, company_role, metadata_version,"
                + " issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type, recipient_name,"
                + " total_amount, review_status, nfse_competence, iss_withheld, withheld_iss_amount, nfse_pis_cofins_withheld,"
                + " pis_amount, cofins_amount, withheld_irrf_amount, withheld_csll_amount, withheld_inss_amount, withheld_pis_amount,"
                + " icms_st_amount)"
                + " VALUES (?, ?, ?, 'it', ?, 'SIEG', ?, ?, ?, ?, 'xml/it.xml', ?, ?, ?, ?, 6, '11222333000181', 'CNPJ', 'Fornecedor Ficticio',"
                + " '44555666000199', 'CNPJ', 'Cliente Ficticio', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", documents);
        jdbc.batchUpdate("INSERT INTO fiscal_document_items (id, document_id, item_number, cfop, total_amount, ibs_cbs_cst, ibs_amount,"
                + " ibs_state_amount, ibs_city_amount, cbs_amount) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", items);
        cache.evictAll();
    }

    @AfterEach
    void cleanUp() {
        if (it != null) {
            it.removeAll();
        }
        cache.evictAll();
    }

    /** One note of company {@code c}: type, month and values drawn from a fixed seed. */
    private static void seed(String company, int c, int n, Random random, List<Object[]> documents, List<Object[]> items) {
        String id = UUID.randomUUID().toString();
        int kind = random.nextInt(6); // 0-1 NF-e sale, 2 NF-e purchase, 3 NFC-e sale, 4 NFS-e taken, 5 NFS-e provided
        LocalDateTime issued = LocalDateTime.of(2025, 8, 1, 10, 0).plusDays(random.nextInt(470)).plusMinutes(random.nextInt(600));
        boolean outbound = kind == 0 || kind == 1 || kind == 3 || kind == 5;
        String type = kind <= 2 ? "NFE" : kind == 3 ? "NFCE" : "NFSE";
        String role = kind == 4 ? "TAKER" : outbound ? "ISSUER" : "RECIPIENT";
        String status = random.nextInt(20) == 0 ? "CANCELED" : "AUTHORIZED";
        int deleted = random.nextInt(40) == 0 ? 1 : 0;
        String review = outbound ? null : new String[]{null, "PENDING", "REVIEWED", "DIVERGENT"}[random.nextInt(4)];
        boolean nfse = "NFSE".equals(type);
        int withholding = random.nextInt(6); // NFS-e: 0 nothing, 1 ISS, 2 ISS without value, 3 PIS/COFINS, 4 IRRF+CSLL, 5 INSS
        documents.add(new Object[]{id, deleted, Timestamp.valueOf(NOW), type, company, "K" + c + "-" + n + "-" + id.substring(0, 8),
                "NFCE".equals(type) ? "65" : "55", String.valueOf(1000 + n), outbound ? "OUTBOUND" : "INBOUND", status,
                Timestamp.valueOf(issued), role, money(random, 100_000),
                review, nfse ? Date.valueOf(issued.toLocalDate()) : null,
                nfse ? (withholding == 1 || withholding == 2) : null, nfse && withholding == 1 ? money(random, 5_000) : null,
                nfse ? withholding == 3 : null,
                nfse ? money(random, 900) : null, nfse ? money(random, 3_000) : null,
                nfse && withholding == 4 ? money(random, 1_500) : null, nfse && withholding == 4 ? money(random, 1_000) : null,
                nfse && withholding == 5 ? money(random, 11_000) : null,
                // a goods note with a federal retention now and then, a purchase with ICMS-ST
                !nfse && random.nextInt(10) == 0 ? money(random, 700) : null,
                kind == 2 && random.nextInt(4) == 0 ? money(random, 4_000) : null});
        if (nfse) {
            return;
        }
        String[] cfops = outbound ? new String[]{"5102", "5101", "6102", "5933", "5949", "5405"}
                : new String[]{"1102", "1202", "2102", "1556", "5202"};
        int count = 1 + random.nextInt(4);
        for (int i = 0; i < count; i++) {
            boolean ibs = issued.getYear() == 2026 && random.nextBoolean();
            items.add(new Object[]{UUID.randomUUID().toString(), id, i + 1, cfops[random.nextInt(cfops.length)], money(random, 80_000),
                    ibs ? "000" : null, ibs && random.nextBoolean() ? money(random, 50) : null, ibs ? money(random, 30) : null,
                    ibs ? money(random, 20) : null, ibs ? money(random, 400) : null});
        }
    }

    private static BigDecimal money(Random random, int maxCents) {
        return BigDecimal.valueOf(1 + random.nextInt(maxCents), 2);
    }

    @Test
    void portfolioAssessmentInSlicesEqualsEachCompanyAndTheTables() throws Exception {
        assertThat(COMPANIES).isGreaterThan(2 * InListChunks.SIZE);
        JsonNode portfolio = it.ok(get(ReformItSupport.BASE + "/fiscal/apuracao?month=" + MONTH), token);
        assertThat(portfolio).hasSize(COMPANIES);
        Map<String, JsonNode> byCompany = new HashMap<>();
        portfolio.forEach(row -> byCompany.put(row.get("companyId").asText(), row));

        // each company alone (one id, no slicing, its own query of the first sale)
        for (String company : companies) {
            JsonNode alone = it.ok(get(ReformItSupport.BASE + "/fiscal/apuracao/" + company + "?month=" + MONTH), token);
            ObjectNode expected = (ObjectNode) alone.deepCopy();
            ObjectNode actual = (ObjectNode) byCompany.get(company).deepCopy();
            expected.remove("history");
            actual.remove("history");
            assertThat(actual).as("company " + company).isEqualTo(expected);
        }

        // and the sums read straight from the tables, in cents
        String active = " d.deleted = 0 AND d.status <> 'CANCELED' AND d.issue_date >= '2026-10-01' AND d.issue_date < '2026-11-01'";
        Map<String, Long> resales = centsByCompany("SELECT d.company_id, SUM(i.total_amount) FROM fiscal_document_items i"
                + " JOIN fiscal_documents d ON d.id = i.document_id WHERE d.direction = 'OUTBOUND' AND i.cfop IN ('5102', '6102', '5405')"
                + " AND" + active + " GROUP BY d.company_id");
        Map<String, Long> issued = countByCompany("SELECT d.company_id, COUNT(*) FROM fiscal_documents d WHERE d.document_type IN"
                + " ('NFE', 'NFCE') AND d.direction = 'OUTBOUND' AND" + active + " GROUP BY d.company_id");
        Map<String, Long> toReview = countByCompany("SELECT d.company_id, COUNT(*) FROM fiscal_documents d WHERE d.document_type IN"
                + " ('NFE', 'NFCE') AND d.direction = 'INBOUND' AND (d.review_status IS NULL OR d.review_status = 'PENDING') AND"
                + active + " GROUP BY d.company_id");
        Map<String, Long> cbs = centsByCompany("SELECT d.company_id, SUM(i.cbs_amount) FROM fiscal_document_items i"
                + " JOIN fiscal_documents d ON d.id = i.document_id WHERE d.direction = 'OUTBOUND' AND i.ibs_cbs_cst IS NOT NULL AND"
                + active + " GROUP BY d.company_id");
        int withIbsCbs = 0;
        for (String company : companies) {
            JsonNode row = byCompany.get(company);
            assertThat(cents(row.get("revenue").get("resales"))).as("resales " + company).isEqualTo(resales.getOrDefault(company, 0L));
            assertThat(row.get("invoicesIssued").asLong()).as("issued " + company).isEqualTo(issued.getOrDefault(company, 0L));
            assertThat(row.get("closing").get("pendingReviews").asLong()).isEqualTo(toReview.getOrDefault(company, 0L));
            if (cbs.containsKey(company)) {
                assertThat(cents(row.get("ibsCbs").get("debitoCbs"))).isEqualTo(cbs.get(company));
                withIbsCbs++;
            }
        }
        assertThat(withIbsCbs).as("the scenario has IBS/CBS in the month").isPositive();
        assertThat(portfolio.findValues("rbt12Proportional").stream().filter(JsonNode::asBoolean).count())
                .as("some companies start inside the window").isPositive();
    }

    @Test
    void portfolioRetentionsInSlicesEqualEachCompanyAndTheTables() throws Exception {
        JsonNode screen = it.ok(get(ReformItSupport.BASE + "/retencoes?competencia=" + MONTH), token);
        Set<String> portfolio = rows(screen);
        Set<String> union = new TreeSet<>();
        for (String company : companies) {
            union.addAll(rows(it.ok(get(ReformItSupport.BASE + "/retencoes?companyId=" + company + "&competencia=" + MONTH), token)));
        }
        assertThat(portfolio).isEqualTo(union).isNotEmpty();

        // the NFS-e side straight from the tables: ISS, IRRF and INSS withheld in the competence
        String nfse = " FROM fiscal_documents d JOIN companies c ON c.id = d.company_id WHERE c.accounting_firm_id = ?"
                + " AND d.document_type = 'NFSE' AND d.deleted = 0 AND d.status <> 'CANCELED'"
                + " AND d.nfse_competence BETWEEN '2026-10-01' AND '2026-10-31' AND d.company_role IN ('TAKER', 'ISSUER')";
        Map<String, Long> expected = new TreeMap<>();
        expected.put("ISS", jdbc.queryForObject("SELECT COALESCE(SUM(d.withheld_iss_amount), 0) * 100" + nfse
                + " AND d.iss_withheld = 1 AND d.withheld_iss_amount > 0", BigDecimal.class, firm).longValueExact());
        expected.put("IRRF", jdbc.queryForObject("SELECT COALESCE(SUM(d.withheld_irrf_amount), 0) * 100" + nfse
                + " AND d.withheld_irrf_amount > 0", BigDecimal.class, firm).longValueExact());
        expected.put("INSS", jdbc.queryForObject("SELECT COALESCE(SUM(d.withheld_inss_amount), 0) * 100" + nfse
                + " AND d.withheld_inss_amount > 0", BigDecimal.class, firm).longValueExact());
        expected.put("PIS", jdbc.queryForObject("SELECT COALESCE(SUM(d.pis_amount), 0) * 100" + nfse
                + " AND d.nfse_pis_cofins_withheld = 1 AND d.pis_amount > 0", BigDecimal.class, firm).longValueExact());
        Map<String, Long> actual = new TreeMap<>();
        for (JsonNode row : screen.get("rows")) {
            if ("NFSE".equals(row.get("documentType").asText())) {
                actual.merge(row.get("tax").asText(), cents(row.get("amount")), Long::sum);
            }
        }
        for (Map.Entry<String, Long> tax : expected.entrySet()) {
            assertThat(actual.getOrDefault(tax.getKey(), 0L)).as("NFS-e " + tax.getKey()).isEqualTo(tax.getValue());
            assertThat(tax.getValue()).as("the scenario has " + tax.getKey()).isPositive();
        }
    }

    /** The NFS-e the query no longer loads give nothing; each kind of withholding still gives its retention or issue. */
    @Test
    void nfseFilterKeepsEveryRetentionAndIssue() {
        String company = companies.getFirst();
        jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", company);
        jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ?", company);
        nfse(company, "nothing", false, null, false, null, null, null);
        nfse(company, "iss", true, "12.34", false, null, null, null);
        nfse(company, "issNoValue", true, null, false, null, null, null);
        nfse(company, "pisCofins", false, null, true, null, null, null);
        nfse(company, "irrf", false, null, false, "15.00", null, null);
        nfse(company, "inss", false, null, false, null, null, "110.00");
        nfse(company, "informedPisOnly", false, null, false, null, "0.00", null);

        RetentionCalculator.Result result = transactionTemplate.execute(status -> {
            Company entity = companyRepository.findById(UUID.fromString(company)).orElseThrow();
            return retentionCalculator.compute(List.of(entity), MONTH);
        });

        Map<String, List<String>> byNote = result.retentions().stream().collect(Collectors.groupingBy(RetentionCalculator.Retention::numero,
                TreeMap::new, Collectors.mapping(retention -> retention.tax() + "=" + retention.amount().toPlainString(), Collectors.toList())));
        assertThat(byNote).containsOnlyKeys("iss", "pisCofins", "irrf", "inss");
        assertThat(byNote.get("iss")).containsExactly("ISS=12.34");
        assertThat(byNote.get("pisCofins")).containsExactly("PIS=6.50", "COFINS=30.00");
        assertThat(byNote.get("irrf")).containsExactly("IRRF=15.00");
        assertThat(byNote.get("inss")).containsExactly("INSS=110.00");
        assertThat(result.issues()).extracting(RetentionCalculator.Issue::numero, RetentionCalculator.Issue::kind)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("issNoValue", RetentionCalculator.Issue.ISS_WITHOUT_VALUE));
    }

    private void nfse(String company, String number, boolean issWithheld, String issAmount, boolean pisCofinsWithheld,
                      String irrf, String withheldPis, String inss) {
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                        + " access_key, model, number, xml_file_path, direction, status, issue_date, company_role, metadata_version,"
                        + " issuer_document, issuer_document_type, issuer_name, total_amount, nfse_competence, iss_withheld,"
                        + " withheld_iss_amount, nfse_pis_cofins_withheld, pis_amount, cofins_amount, withheld_irrf_amount,"
                        + " withheld_pis_amount, withheld_inss_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFSE', 'SIEG', ?, ?, '55', ?, 'xml/it.xml', 'INBOUND', 'AUTHORIZED', ?, 'TAKER', 6,"
                        + " '11222333000181', 'CNPJ', 'Prestador Ficticio', 1000.00, ?, ?, ?, ?, 6.50, 30.00, ?, ?, ?)",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), company, "NFSE-" + number + "-" + UUID.randomUUID(), number,
                Timestamp.valueOf(LocalDateTime.of(2026, 10, 15, 10, 0)), Date.valueOf(LocalDate.of(2026, 10, 15)), issWithheld,
                issAmount == null ? null : new BigDecimal(issAmount), pisCofinsWithheld, irrf == null ? null : new BigDecimal(irrf),
                withheldPis == null ? null : new BigDecimal(withheldPis), inss == null ? null : new BigDecimal(inss));
    }

    private static Set<String> rows(JsonNode screen) {
        Set<String> rows = new TreeSet<>();
        for (JsonNode row : screen.get("rows")) {
            rows.add(row.get("key").asText() + "=" + cents(row.get("amount")) + ":" + row.get("action").asText()
                    + ":" + row.get("undue").asBoolean() + ":" + row.get("dueDate").asText());
        }
        return rows;
    }

    private static long cents(JsonNode value) {
        return value == null || value.isNull() ? 0 : value.decimalValue().movePointRight(2).longValueExact();
    }

    private Map<String, Long> centsByCompany(String sql) {
        Map<String, Long> result = new HashMap<>();
        jdbc.query(sql, rs -> {
            result.put(rs.getString(1), rs.getBigDecimal(2).movePointRight(2).longValueExact());
        });
        return result;
    }

    private Map<String, Long> countByCompany(String sql) {
        Map<String, Long> result = new HashMap<>();
        jdbc.query(sql, rs -> {
            result.put(rs.getString(1), rs.getLong(2));
        });
        return result;
    }
}
