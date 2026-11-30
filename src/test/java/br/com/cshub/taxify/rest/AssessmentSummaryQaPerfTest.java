package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.assessment.TaxAssessmentCache;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryRefresher;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The first opening of the firm's Apuração with a cold buffer pool, notes vs monthly summary, on a disposable MySQL
 * with a buffer pool smaller than the notes (as on the EC2: 128 MB for ~660 MB). Fictitious mass of the size of the
 * CS Hub firm (306 companies, rows of ~1.5 KB scattered by random UUID keys). Manual, in steps, with a restart of the
 * MySQL container in between (the cold cache):
 * <ol>
 *   <li>{@code QA_PERF_STEP=generate}: the mass, the answers read from the notes saved in {@code target/asum-perf/},
 *       the backfill of the summary timed, and the same answers from the summary compared with them;</li>
 *   <li>{@code QA_PERF_STEP=measure} (after {@code docker restart}): the first opening and three more, with the time,
 *       the pages read from disk ({@code Innodb_buffer_pool_reads}) and the rows examined; run once with
 *       {@code TAXIFY_ASSESSMENT_SUMMARY_ENABLED=false} (before) and once without (after).</li>
 * </ol>
 * Only with QA_PERF=1 and DB_HOST=localhost (never in the suite).
 */
@EnabledIfEnvironmentVariable(named = "QA_PERF", matches = "1")
@TaxifySpringBootTest
@TestPropertySource(properties = {"fiscal-xml.tax-detail-backfill.enabled=false", "taxify.cte.reparse-enabled=false",
        "taxify.cte.link-enabled=false"})
class AssessmentSummaryQaPerfTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 9, 0);
    private static final String FIRM = "00000000-0000-0000-0000-00000000a5e1";
    private static final int COMPANIES = Integer.parseInt(System.getenv().getOrDefault("QA_PERF_COMPANIES", "306"));
    private static final int NOTES = Integer.parseInt(System.getenv().getOrDefault("QA_PERF_NOTES", "600"));
    private static final String SCHEMA = System.getenv().getOrDefault("DB_NAME", "taxify_test");
    private static final Path OUT = Path.of("target", "asum-perf");
    private static final List<String> MONTHS = List.of("2025-12", "2026-06", "2026-10", "2026-11");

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
    private MonthlySummaryRefresher refresher;

    private ReformItSupport it;

    @Test
    void firstOpening() throws Exception {
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).startsWith("jdbc:mysql://localhost:");
        System.out.println("QA-PERF jdbc=" + url.replaceAll("\\?.*", ""));
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "qaperf");
        String step = System.getenv().getOrDefault("QA_PERF_STEP", "measure");
        if ("generate".equals(step)) {
            generate();
            backfillAndCompare();
            return;
        }
        if ("rebuild".equals(step)) {
            jdbc.update("DELETE FROM assessment_summary_companies");
            backfillAndCompare();
            return;
        }
        String admin = it.token("it.asumperfadmin");
        System.out.println("QA-PERF summary built=" + count("SELECT COUNT(*) FROM assessment_summary_companies")
                + " bufferPool=" + jdbc.queryForObject("SELECT @@innodb_buffer_pool_size", Long.class) / (1024 * 1024) + "MB");
        for (int i = 0; i < 4; i++) {
            cache.evictAll();
            measure(i == 0 ? "first(cold)" : "next" + i, admin, "/fiscal/apuracao?month=2026-10");
        }
        cache.evictAll();
        String company = jdbc.queryForObject("SELECT id FROM companies WHERE accounting_firm_id = ? ORDER BY name LIMIT 1 OFFSET 3",
                String.class, FIRM);
        measure("company", admin, "/fiscal/apuracao/" + company + "?month=2026-10");
    }

    private void generate() throws Exception {
        long t0 = System.currentTimeMillis();
        it.rawFirm(FIRM, "Escritorio Perf Resumo", "ACTIVE");
        it.user(FIRM, "it.asumperfadmin", "ADMIN", null);
        jdbc.execute("DROP TABLE IF EXISTS qa_seq");
        jdbc.execute("CREATE TABLE qa_seq (n INT PRIMARY KEY)");
        StringBuilder values = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            values.append(i == 0 ? "" : ",").append("(").append(i).append(")");
        }
        jdbc.execute("INSERT INTO qa_seq VALUES " + values);
        Timestamp at = Timestamp.valueOf(NOW);
        String[] regimes = {"SIMPLES_NACIONAL", "LUCRO_PRESUMIDO", "SIMPLES_NACIONAL", "LUCRO_REAL", "MEI", "SIMPLES_NACIONAL"};
        List<Object[]> docs = new ArrayList<>();
        List<Object[]> companies = new ArrayList<>();
        for (int i = 0; i < COMPANIES; i++) {
            String doc = UUID.randomUUID().toString();
            docs.add(new Object[]{doc, at, ReformItSupport.cnpj(String.format("%08d", 21_000_000 + i), "0001")});
            companies.add(new Object[]{UUID.randomUUID().toString(), at, FIRM, doc, String.format("Perf Resumo %04d Ltda", i),
                    regimes[i % regimes.length],
                    i % 3 == 0 ? java.sql.Date.valueOf("2020-03-01") : (i % 3 == 1 ? null : java.sql.Date.valueOf("2026-02-10"))});
        }
        jdbc.batchUpdate("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", docs);
        jdbc.batchUpdate("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf,"
                + " tax_regime_type, opening_date) VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE', ?, ?)", companies);
        // NOTES notes per company from 2025-06 to 2026-11: n%8 0-3 NF-e (even inbound, odd outbound), 4-5 outbound NFC-e,
        // 6-7 NFS-e; 4% canceled, 1% deleted; ~1.5 KB per row (the file path and the parties padded, as the real ones)
        String type = "ELT(1 + (s.n % 8), 'NFE','NFE','NFE','NFE','NFCE','NFCE','NFSE','NFSE')";
        String outbound = "(s.n % 8 IN (1, 3, 4, 5, 7))";
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " access_key, model, series, number, xml_file_path, direction, status, issue_date, company_role, metadata_version,"
                + " issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type, recipient_name,"
                + " issuer_address_street, recipient_address_street, operation_nature, total_amount, review_status)"
                + " SELECT UUID(), IF(s.n % 100 = 17, 1, 0), NOW(), 'qa', " + type + ", 'SIEG', c.id,"
                + " LPAD(CONCAT(CRC32(c.id), s.n), 44, '7'), IF(s.n % 8 IN (4, 5), '65', '55'), '1', CAST(1000 + s.n AS CHAR),"
                + " CONCAT('xml/', c.id, '/', REPEAT(MD5(CONCAT(c.id, s.n)), 24)), IF(" + outbound + ", 'OUTBOUND', 'INBOUND'),"
                + " IF(s.n % 25 = 3, 'CANCELED', 'AUTHORIZED'),"
                + " TIMESTAMP('2025-06-01') + INTERVAL ((s.n * 545 DIV " + NOTES + ") * 24 + (CRC32(c.id) % 23)) HOUR,"
                + " CASE WHEN s.n % 8 = 6 THEN 'TAKER' WHEN " + outbound + " THEN 'ISSUER' ELSE 'RECIPIENT' END, 6,"
                + " LPAD(CRC32(CONCAT(c.id, s.n)) % 99999999, 14, '1'), 'CNPJ', CONCAT('Fornecedor Ficticio ', s.n % 40, ' Ltda ', REPEAT('x', 120)),"
                + " LPAD(CRC32(CONCAT(s.n, c.id)) % 99999999, 14, '2'), 'CNPJ', CONCAT('Cliente Ficticio ', s.n % 50, ' S.A. ', REPEAT('y', 120)),"
                + " REPEAT('Rua Ficticia de Teste ', 9), REPEAT('Avenida Ficticia de Teste ', 7), 'VENDA DE MERCADORIA',"
                + " ROUND(100 + (CRC32(CONCAT(c.id, 't', s.n)) % 500000) / 100, 2),"
                + " IF(" + outbound + ", NULL, ELT(1 + (s.n % 4), NULL, 'PENDING', 'REVIEWED', 'DIVERGENT'))"
                + " FROM companies c JOIN qa_seq s ON s.n < " + NOTES + " WHERE c.accounting_firm_id = ?", FIRM);
        System.out.println("QA-PERF gen documents ms=" + (System.currentTimeMillis() - t0));
        String outCfop = "ELT(1 + ((s.n + CRC32(d.id)) % 6), '5102', '6102', '5101', '5405', '5933', '5949')";
        String inCfop = "ELT(1 + ((s.n + CRC32(d.id)) % 5), '1102', '2102', '1202', '1556', '1403')";
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, description, ncm, cfop, total_amount,"
                + " pis_cst, cofins_cst, icms_cst, ibs_cbs_cst, ibs_amount, ibs_state_amount, ibs_city_amount, cbs_amount)"
                + " SELECT UUID(), d.id, s.n + 1, CONCAT('P', s.n), REPEAT('Produto ficticio de teste ', 4), CONCAT('2203', LPAD(s.n, 4, '0')),"
                + " IF(d.direction = 'OUTBOUND', " + outCfop + ", " + inCfop + "),"
                + " ROUND(((CRC32(CONCAT(d.id, s.n)) % 100000) / 100), 2), '01', '01', '00',"
                + " IF(d.issue_date >= '2026-01-01' AND CRC32(d.id) % 3 = 0, '000', NULL),"
                + " IF(d.issue_date >= '2026-01-01' AND CRC32(d.id) % 3 = 0 AND s.n % 2 = 0, 0.10, NULL),"
                + " IF(d.issue_date >= '2026-01-01' AND CRC32(d.id) % 3 = 0, 0.07, NULL),"
                + " IF(d.issue_date >= '2026-01-01' AND CRC32(d.id) % 3 = 0, 0.03, NULL),"
                + " IF(d.issue_date >= '2026-01-01' AND CRC32(d.id) % 3 = 0, 0.90, NULL)"
                + " FROM fiscal_documents d JOIN qa_seq s ON s.n < 1 + (CRC32(d.id) % 6)"
                + " JOIN companies c ON c.id = d.company_id WHERE c.accounting_firm_id = ? AND d.document_type IN ('NFE', 'NFCE')", FIRM);
        System.out.println("QA-PERF gen items ms=" + (System.currentTimeMillis() - t0));
        jdbc.execute("ANALYZE TABLE fiscal_documents, fiscal_document_items, companies");
        System.out.println("QA-PERF mass documents=" + count("SELECT COUNT(*) FROM fiscal_documents")
                + " items=" + count("SELECT COUNT(*) FROM fiscal_document_items") + " " + sizes());
    }

    private void backfillAndCompare() throws Exception {
        // answers from the notes (nothing built yet), then the backfill, then the same answers from the summary
        String admin = it.token("it.asumperfadmin");
        List<String> ids = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ? ORDER BY name", String.class, FIRM);
        Map<String, JsonNode> fromNotes = answers(admin, ids);
        long backfill = System.currentTimeMillis();
        for (String id : ids) {
            refresher.refresh(UUID.fromString(id), true);
        }
        System.out.println("QA-PERF backfill companies=" + ids.size() + " ms=" + (System.currentTimeMillis() - backfill)
                + " cfopRows=" + count("SELECT COUNT(*) FROM assessment_month_cfop_totals")
                + " totalsRows=" + count("SELECT COUNT(*) FROM assessment_month_totals") + " " + sizes());
        Map<String, JsonNode> fromSummary = answers(admin, ids);
        Files.createDirectories(OUT);
        List<String> mismatches = new ArrayList<>();
        fromNotes.forEach((path, body) -> {
            if (!body.equals(fromSummary.get(path))) {
                mismatches.add(path);
            }
        });
        Files.writeString(OUT.resolve("compared.txt"), "answers=" + fromNotes.size() + " mismatches=" + mismatches, StandardCharsets.UTF_8);
        System.out.println("QA-PERF equivalence answers=" + fromNotes.size() + " mismatches=" + mismatches);
        assertThat(mismatches).isEmpty();
    }

    private Map<String, JsonNode> answers(String token, List<String> ids) throws Exception {
        Map<String, JsonNode> answers = new HashMap<>();
        for (String month : MONTHS) {
            cache.evictAll();
            answers.put("firm-" + month, it.ok(get(ReformItSupport.BASE + "/fiscal/apuracao?month=" + month), token));
            for (int i = 0; i < ids.size(); i += 17) {
                String path = "/fiscal/apuracao/" + ids.get(i) + "?month=" + month;
                answers.put(path, it.ok(get(ReformItSupport.BASE + path), token));
            }
        }
        return answers;
    }

    private void measure(String name, String token, String path) throws Exception {
        Map<String, long[]> before = digests();
        long disk = status("Innodb_buffer_pool_reads");
        long pages = status("Innodb_buffer_pool_read_requests");
        long t = System.nanoTime();
        it.ok(get(ReformItSupport.BASE + path), token);
        long ms = (System.nanoTime() - t) / 1_000_000;
        disk = status("Innodb_buffer_pool_reads") - disk;
        pages = status("Innodb_buffer_pool_read_requests") - pages;
        Map<String, long[]> after = digests();
        long statements = 0;
        long examined = 0;
        Map<String, long[]> diff = new HashMap<>();
        for (Map.Entry<String, long[]> entry : after.entrySet()) {
            long[] old = before.getOrDefault(entry.getKey(), new long[3]);
            statements += entry.getValue()[0] - old[0];
            examined += entry.getValue()[1] - old[1];
            if (entry.getValue()[0] > old[0]) {
                diff.put(entry.getKey(), new long[]{entry.getValue()[0] - old[0], entry.getValue()[1] - old[1], entry.getValue()[2] - old[2]});
            }
        }
        System.out.println("QA-PERF " + name + " " + path + " ms=" + ms + " diskReads=" + disk + " pageRequests=" + pages
                + " statements=" + statements + " rowsExamined=" + examined);
        diff.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[2], a.getValue()[2])).limit(5)
                .forEach(e -> System.out.println("QA-PERF   top n=" + e.getValue()[0] + " ms=" + e.getValue()[2] / 1_000_000_000L
                        + " examined=" + e.getValue()[1] + " " + e.getKey().substring(e.getKey().indexOf(' ') + 1)));
    }

    private Map<String, long[]> digests() {
        Map<String, long[]> result = new HashMap<>();
        jdbc.query("SELECT CONCAT(DIGEST, ' ', LEFT(DIGEST_TEXT, 110)), COUNT_STAR, SUM_ROWS_EXAMINED, SUM_TIMER_WAIT"
                + " FROM performance_schema.events_statements_summary_by_digest"
                + " WHERE SCHEMA_NAME = ? AND DIGEST_TEXT NOT LIKE '%performance_schema%'", rs -> {
                    result.put(rs.getString(1), new long[]{rs.getLong(2), rs.getLong(3), rs.getLong(4)});
                }, SCHEMA);
        return result;
    }

    private String sizes() {
        StringBuilder out = new StringBuilder();
        jdbc.query("SELECT table_name, ROUND((data_length + index_length) / 1048576) AS mb, ROUND(avg_row_length) AS avg"
                + " FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN ('fiscal_documents',"
                + " 'fiscal_document_items', 'assessment_month_cfop_totals', 'assessment_month_totals')", rs -> {
                    out.append(rs.getString(1)).append('=').append(rs.getLong(2)).append("MB(avgRow=").append(rs.getLong(3)).append(") ");
                });
        return out.toString().trim();
    }

    private long status(String variable) {
        return Long.parseLong(jdbc.queryForObject("SELECT VARIABLE_VALUE FROM performance_schema.global_status WHERE VARIABLE_NAME = ?",
                String.class, variable));
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }
}
