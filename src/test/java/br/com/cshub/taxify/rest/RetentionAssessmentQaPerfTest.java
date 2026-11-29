package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.assessment.TaxAssessmentCache;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Desempenho da tela de retenções e da apuração da carteira com massa fictícia do tamanho do escritório CS Hub (306
 * empresas, ~61 mil notas NF-e/NFC-e/NFS-e em 18 meses, ~150 mil itens) num banco descartável. Mede cada endpoint
 * (frio: cache da apuração limpo antes de cada chamada), as consultas por digest (performance_schema) e imprime o
 * EXPLAIN das consultas pesadas. Grava as respostas em {@code target/perf-baseline/} na primeira execução e, nas
 * seguintes, compara com elas (o resultado tem de ser idêntico depois de uma otimização).
 *
 * <p>Só roda com QA_PERF=1 e DB_HOST=localhost (medição manual; nunca na suíte).
 */
@EnabledIfEnvironmentVariable(named = "QA_PERF", matches = "1")
@TaxifySpringBootTest
@TestPropertySource(properties = {"fiscal-xml.tax-detail-backfill.enabled=false", "taxify.cte.reparse-enabled=false",
        "taxify.cte.link-enabled=false"})
class RetentionAssessmentQaPerfTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 9, 0);
    private static final String FIRM = "00000000-0000-0000-0000-00000000fe71";
    private static final int COMPANIES = Integer.parseInt(System.getenv().getOrDefault("QA_PERF_COMPANIES", "306"));
    private static final int NOTES = Integer.parseInt(System.getenv().getOrDefault("QA_PERF_NOTES", "200"));
    private static final String SCHEMA = System.getenv().getOrDefault("DB_NAME", "taxify_test");
    private static final Path BASELINE = Path.of("target", "perf-baseline");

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

    private ReformItSupport it;

    @Test
    void largeMass() throws Exception {
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).startsWith("jdbc:mysql://localhost:");
        System.out.println("QA-PERF jdbc=" + url.replaceAll("\\?.*", ""));
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "qaperf");
        if (count("SELECT COUNT(*) FROM accounting_firms WHERE id = '" + FIRM + "'") == 0) {
            generate();
        }
        System.out.println("QA-PERF mass companies=" + count("SELECT COUNT(*) FROM companies WHERE accounting_firm_id = '" + FIRM + "'")
                + " documents=" + count("SELECT COUNT(*) FROM fiscal_documents")
                + " items=" + count("SELECT COUNT(*) FROM fiscal_document_items"));
        jdbc.execute("ANALYZE TABLE fiscal_documents, fiscal_document_items, companies, company_tax_regimes");
        String admin = it.token("it.perfadmin");
        List<String> ids = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ? ORDER BY name", String.class, FIRM);

        explains("all", ids);
        explains("chunk100", ids.subList(0, 100));

        Map<String, String> paths = new LinkedHashMap<>();
        paths.put("apuracao-firm-2026-10", "/fiscal/apuracao?month=2026-10");
        paths.put("apuracao-company-2026-10", "/fiscal/apuracao/" + ids.get(3) + "?month=2026-10");
        paths.put("retencoes-firm-2026-10", "/retencoes?competencia=2026-10");
        paths.put("retencoes-company-2026-10", "/retencoes?companyId=" + ids.get(3) + "&competencia=2026-10");
        for (Map.Entry<String, String> path : paths.entrySet()) {
            measure(path.getKey(), admin, path.getValue(), 5);
        }
        // apuração da carteira com o cache em memória quente (o que a tela vê na segunda abertura)
        it.ok(get(ReformItSupport.BASE + "/fiscal/apuracao?month=2026-10"), admin);
        List<Long> warm = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            long t = System.nanoTime();
            it.ok(get(ReformItSupport.BASE + "/fiscal/apuracao?month=2026-10"), admin);
            warm.add((System.nanoTime() - t) / 1_000_000);
        }
        report("apuracao-firm-2026-10 warm-cache", warm);

        // equivalência: as mesmas respostas antes e depois, em vários meses e empresas
        List<String> checks = new ArrayList<>();
        for (String month : List.of("2025-12", "2026-01", "2026-06", "2026-10", "2026-11")) {
            checks.add("/fiscal/apuracao?month=" + month);
            checks.add("/retencoes?competencia=" + month);
            for (int i = 0; i < ids.size(); i += 37) {
                checks.add("/fiscal/apuracao/" + ids.get(i) + "?month=" + month);
                checks.add("/retencoes?companyId=" + ids.get(i) + "&competencia=" + month);
            }
        }
        Files.createDirectories(BASELINE);
        int compared = 0;
        int written = 0;
        List<String> mismatches = new ArrayList<>();
        for (String path : checks) {
            cache.evictAll();
            JsonNode body = it.ok(get(ReformItSupport.BASE + path), admin);
            Path file = BASELINE.resolve(path.replaceAll("[^A-Za-z0-9-]", "_") + ".json");
            if (Files.exists(file)) {
                JsonNode expected = json.readTree(Files.readString(file, StandardCharsets.UTF_8));
                if (!body.equals(expected)) {
                    mismatches.add(path);
                    Files.writeString(Path.of(file + ".actual"), json.writeValueAsString(body), StandardCharsets.UTF_8);
                }
                compared++;
            } else {
                Files.writeString(file, json.writeValueAsString(body), StandardCharsets.UTF_8);
                written++;
            }
        }
        System.out.println("QA-PERF baseline compared=" + compared + " written=" + written + " mismatches=" + mismatches);
        assertThat(mismatches).as("answers different from the baseline").isEmpty();
    }

    // ------------------------------------------------------------------ massa

    private void generate() {
        long t0 = System.currentTimeMillis();
        it.rawFirm(FIRM, "Escritorio Perf Retencoes", "ACTIVE");
        it.user(FIRM, "it.perfadmin", "ADMIN", null);
        String fiscal = it.user(FIRM, "it.perffiscal", "EMPLOYEE", "FISCAL");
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
        List<Object[]> periods = new ArrayList<>();
        List<Object[]> portfolio = new ArrayList<>();
        for (int i = 0; i < COMPANIES; i++) {
            String id = UUID.randomUUID().toString();
            String doc = UUID.randomUUID().toString();
            docs.add(new Object[]{doc, at, ReformItSupport.cnpj(String.format("%08d", 20_000_000 + i), "0001")});
            companies.add(new Object[]{id, at, FIRM, doc, String.format("Perf Retencao %04d Ltda", i), regimes[i % regimes.length],
                    i % 3 == 0 ? java.sql.Date.valueOf("2020-03-01") : (i % 3 == 1 ? null : java.sql.Date.valueOf("2026-02-10"))});
            if (i % 4 == 0) {
                periods.add(new Object[]{UUID.randomUUID().toString(), java.sql.Date.valueOf("2026-01-01"), at, "LUCRO_PRESUMIDO", id});
            }
            if (i < 120) {
                portfolio.add(new Object[]{fiscal, id, at});
            }
        }
        jdbc.batchUpdate("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", docs);
        jdbc.batchUpdate("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf,"
                + " tax_regime_type, opening_date) VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE', ?, ?)", companies);
        jdbc.batchUpdate("INSERT INTO company_tax_regimes (id, deleted, valid_from, created_date, tax_regime, company_id, created_by)"
                + " VALUES (?, 0, ?, ?, ?, ?, 'qa')", periods);
        jdbc.batchUpdate("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'MEMBER', 0, ?, 'qa')", portfolio);

        // NOTES notas por empresa espalhadas de 2025-06 a 2026-11: n%8 0-3 NF-e (par entrada, ímpar saída), 4-5 NFC-e de
        // saída, 6 NFS-e tomada, 7 NFS-e prestada; 4% canceladas, 1% excluídas
        String type = "ELT(1 + (s.n % 8), 'NFE','NFE','NFE','NFE','NFCE','NFCE','NFSE','NFSE')";
        String outbound = "(s.n % 8 IN (1, 3, 4, 5, 7))";
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " access_key, model, series, number, xml_file_path, direction, status, issue_date, company_role, metadata_version,"
                + " issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type, recipient_name,"
                + " issuer_address_street, recipient_address_street, operation_nature, total_amount,"
                + " withheld_pis_amount, withheld_cofins_amount, withheld_csll_amount, withheld_irrf_amount, withheld_inss_amount,"
                + " icms_st_amount, review_status, nfse_competence, iss_withheld, withheld_iss_amount, nfse_pis_cofins_withheld,"
                + " nfse_service_description, nfse_incidence_city_code)"
                + " SELECT UUID(), IF(s.n % 100 = 17, 1, 0), NOW(), 'qa', " + type + ", 'SIEG', c.id,"
                + " LPAD(CONCAT(CRC32(c.id), s.n), 44, '7'), IF(s.n % 8 IN (4, 5), '65', '55'), '1', CAST(1000 + s.n AS CHAR),"
                + " 'xml/perf.xml', IF(" + outbound + ", 'OUTBOUND', 'INBOUND'), IF(s.n % 25 = 3, 'CANCELED', 'AUTHORIZED'),"
                + " TIMESTAMP('2025-06-01') + INTERVAL ((s.n * 545 DIV " + NOTES + ") * 24 + (CRC32(c.id) % 23)) HOUR,"
                + " CASE WHEN s.n % 8 = 6 THEN 'TAKER' WHEN " + outbound + " THEN 'ISSUER' ELSE 'RECIPIENT' END, 6,"
                + " LPAD(CRC32(CONCAT(c.id, s.n)) % 99999999, 14, '1'), 'CNPJ', CONCAT('Fornecedor Ficticio ', s.n % 40, ' Ltda'),"
                + " LPAD(CRC32(CONCAT(s.n, c.id)) % 99999999, 14, '2'), 'CNPJ', CONCAT('Cliente Ficticio ', s.n % 50, ' S.A.'),"
                + " 'Rua Ficticia de Teste numero longo para ocupar espaco', 'Avenida Ficticia de Teste tambem longa', 'VENDA DE MERCADORIA',"
                + " ROUND(100 + (CRC32(CONCAT(c.id, 't', s.n)) % 500000) / 100, 2),"
                + " IF(s.n % 8 IN (6, 7) AND s.n % 5 = 0, 6.50, IF(s.n % 50 = 1, 3.25, NULL)),"
                + " IF(s.n % 8 IN (6, 7) AND s.n % 5 = 0, 30.00, NULL), IF(s.n % 8 IN (6, 7) AND s.n % 5 = 0, 10.00, NULL),"
                + " IF(s.n % 8 IN (6, 7) AND s.n % 3 = 0, 15.00, NULL), IF(s.n % 8 IN (6, 7) AND s.n % 7 = 0, 110.00, NULL),"
                + " IF(s.n % 8 IN (0, 2) AND s.n % 10 = 0, 42.17, NULL),"
                + " IF(" + outbound + ", NULL, ELT(1 + (s.n % 4), NULL, 'PENDING', 'REVIEWED', 'DIVERGENT')),"
                + " IF(s.n % 8 IN (6, 7), DATE(TIMESTAMP('2025-06-01') + INTERVAL (s.n * 545 DIV " + NOTES + ") DAY), NULL),"
                + " IF(s.n % 8 IN (6, 7), s.n % 3 = 0, NULL), IF(s.n % 8 IN (6, 7) AND s.n % 3 = 0 AND s.n % 9 <> 0, 25.00, NULL),"
                + " IF(s.n % 8 IN (6, 7), s.n % 5 = 0, NULL),"
                + " IF(s.n % 8 IN (6, 7), REPEAT('Servico ficticio de consultoria contabil. ', 6), NULL), IF(s.n % 8 IN (6, 7), '2611606', NULL)"
                + " FROM companies c JOIN qa_seq s ON s.n < " + NOTES + " WHERE c.accounting_firm_id = ?", FIRM);
        System.out.println("QA-PERF gen documents ms=" + (System.currentTimeMillis() - t0));
        // itens só nas notas de mercadoria: 1 a 6 por nota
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
    }

    // ------------------------------------------------------------------ EXPLAIN

    private void explains(String label, List<String> companyIds) {
        String ids = companyIds.stream().map(id -> "'" + id + "'").collect(Collectors.joining(","));
        String from = "'2025-10-01 00:00:00'";
        String monthFrom = "'2026-10-01 00:00:00'";
        String to = "'2026-11-01 00:00:00'";
        Map<String, String> queries = new LinkedHashMap<>();
        queries.put("sumByCompanyMonthAndCfop", "SELECT d.company_id, YEAR(d.issue_date), MONTH(d.issue_date), d.direction, i.cfop,"
                + " COALESCE(SUM(i.total_amount), 0) FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id"
                + " WHERE d.company_id IN (" + ids + ") AND d.deleted = 0 AND d.direction IS NOT NULL AND d.status <> 'CANCELED'"
                + " AND d.issue_date >= " + from + " AND d.issue_date < " + to
                + " GROUP BY d.company_id, YEAR(d.issue_date), MONTH(d.issue_date), d.direction, i.cfop");
        queries.put("sumIbsCbsByCompanyAndDirection", "SELECT d.company_id, d.direction, COALESCE(SUM(COALESCE(i.ibs_amount,"
                + " COALESCE(i.ibs_state_amount, 0) + COALESCE(i.ibs_city_amount, 0))), 0), COALESCE(SUM(i.cbs_amount), 0),"
                + " COUNT(DISTINCT d.id) FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id"
                + " WHERE d.company_id IN (" + ids + ") AND d.deleted = 0 AND d.direction IS NOT NULL AND d.status <> 'CANCELED'"
                + " AND i.ibs_cbs_cst IS NOT NULL AND d.issue_date >= " + monthFrom + " AND d.issue_date < " + to
                + " GROUP BY d.company_id, d.direction");
        queries.put("countOutboundByCompany", "SELECT d.company_id, COUNT(d.id) FROM fiscal_documents d WHERE d.document_type IN ('NFE', 'NFCE')"
                + " AND d.company_id IN (" + ids + ") AND d.deleted = 0 AND d.direction = 'OUTBOUND' AND d.status <> 'CANCELED'"
                + " AND d.issue_date >= " + monthFrom + " AND d.issue_date < " + to + " GROUP BY d.company_id");
        queries.put("firstOutboundByCompany", "SELECT d.company_id, MIN(d.issue_date) FROM fiscal_documents d WHERE d.document_type IN ('NFE', 'NFCE')"
                + " AND d.company_id IN (" + ids + ") AND d.deleted = 0 AND d.direction = 'OUTBOUND' AND d.status <> 'CANCELED'"
                + " GROUP BY d.company_id");
        queries.put("nfceMonthsByCompany", "SELECT d.company_id, YEAR(d.issue_date), MONTH(d.issue_date) FROM fiscal_documents d"
                + " WHERE d.document_type = 'NFCE' AND d.company_id IN (" + ids + ") AND d.deleted = 0 AND d.direction = 'OUTBOUND'"
                + " AND d.status <> 'CANCELED' AND d.issue_date >= " + from + " AND d.issue_date < " + to
                + " GROUP BY d.company_id, YEAR(d.issue_date), MONTH(d.issue_date)");
        queries.put("countPendingReviewByCompany", "SELECT d.company_id, COUNT(d.id) FROM fiscal_documents d WHERE d.document_type IN ('NFE', 'NFCE')"
                + " AND d.company_id IN (" + ids + ") AND d.deleted = 0 AND d.direction = 'INBOUND' AND d.status <> 'CANCELED'"
                + " AND (d.review_status IS NULL OR d.review_status = 'PENDING') AND d.issue_date >= " + monthFrom
                + " AND d.issue_date < " + to + " GROUP BY d.company_id");
        queries.put("nfseFindForRetentions", "SELECT d.* FROM fiscal_documents d JOIN companies c ON c.id = d.company_id"
                + " WHERE d.document_type = 'NFSE' AND d.company_id IN (" + ids + ") AND d.deleted = 0 AND d.status <> 'CANCELED'"
                + " AND d.nfse_competence BETWEEN '2026-10-01' AND '2026-10-31'"
                + " AND (d.iss_withheld = 1 OR d.nfse_pis_cofins_withheld = 1 OR d.withheld_irrf_amount > 0"
                + " OR d.withheld_csll_amount > 0 OR d.withheld_inss_amount > 0)");
        queries.put("goodsFindForRetentions", "SELECT d.* FROM fiscal_documents d JOIN companies c ON c.id = d.company_id"
                + " WHERE d.document_type IN ('NFE', 'NFCE') AND d.company_id IN (" + ids + ") AND d.deleted = 0 AND d.status <> 'CANCELED'"
                + " AND d.issue_date >= " + monthFrom + " AND d.issue_date < " + to
                + " AND (d.withheld_pis_amount > 0 OR d.withheld_cofins_amount > 0 OR d.withheld_csll_amount > 0"
                + " OR d.withheld_irrf_amount > 0 OR d.withheld_inss_amount > 0 OR (d.company_role <> 'ISSUER' AND d.icms_st_amount > 0))");
        queries.forEach((name, sql) -> {
            for (Map<String, Object> row : jdbc.queryForList("EXPLAIN " + sql)) {
                System.out.println("QA-PERF explain " + label + " " + name + " table=" + row.get("table") + " type=" + row.get("type") + " key=" + row.get("key")
                        + " rows=" + row.get("rows") + " filtered=" + row.get("filtered") + " extra=" + row.get("Extra"));
            }
            jdbc.queryForList(sql);
            long pages = status("Innodb_buffer_pool_read_requests");
            jdbc.queryForList(sql);
            pages = status("Innodb_buffer_pool_read_requests") - pages;
            List<Long> ms = new ArrayList<>();
            int rows = 0;
            for (int i = 0; i < 3; i++) {
                long t = System.nanoTime();
                rows = jdbc.queryForList(sql).size();
                ms.add((System.nanoTime() - t) / 1_000_000);
            }
            System.out.println("QA-PERF query " + label + " " + name + " rows=" + rows + " pages=" + pages + " ms=" + ms);
        });
    }

    // ------------------------------------------------------------------ medição

    private void measure(String name, String token, String path, int times) throws Exception {
        cache.evictAll();
        it.ok(get(ReformItSupport.BASE + path), token);
        List<Long> ms = new ArrayList<>();
        Map<String, long[]> digests = null;
        for (int i = 0; i < times; i++) {
            cache.evictAll();
            Map<String, long[]> before = digests();
            long pagesBefore = status("Innodb_buffer_pool_read_requests");
            long diskBefore = status("Innodb_buffer_pool_reads");
            long t = System.nanoTime();
            it.ok(get(ReformItSupport.BASE + path), token);
            ms.add((System.nanoTime() - t) / 1_000_000);
            if (i == times - 1) {
                long pages = status("Innodb_buffer_pool_read_requests") - pagesBefore;
                long disk = status("Innodb_buffer_pool_reads") - diskBefore;
                digests = diff(before, digests());
                System.out.println("QA-PERF pages " + name + " bufferPoolReadRequests=" + pages + " diskReads=" + disk);
            }
        }
        report(name, ms);
        long total = digests.values().stream().mapToLong(v -> v[0]).sum();
        long examined = digests.values().stream().mapToLong(v -> v[2]).sum();
        System.out.println("QA-PERF statements " + name + " total=" + total + " rowsExamined=" + examined);
        digests.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1])).limit(8)
                .forEach(e -> System.out.println("QA-PERF digest " + name + " n=" + e.getValue()[0] + " ms=" + e.getValue()[1] / 1_000_000_000L
                        + " examined=" + e.getValue()[2] + " " + e.getKey()));
    }

    private static void report(String name, List<Long> ms) {
        List<Long> sorted = new ArrayList<>(ms);
        Collections.sort(sorted);
        System.out.println("QA-PERF http " + name + " n=" + sorted.size() + " p50=" + sorted.get(sorted.size() / 2) + "ms max="
                + sorted.getLast() + "ms all=" + ms);
    }

    /** digest -> [count, total time in picoseconds]. */
    private Map<String, long[]> digests() {
        Map<String, long[]> result = new HashMap<>();
        jdbc.query("SELECT LEFT(DIGEST_TEXT, 160) AS d, COUNT_STAR AS n, SUM_TIMER_WAIT AS t, SUM_ROWS_EXAMINED AS r"
                + " FROM performance_schema.events_statements_summary_by_digest"
                + " WHERE SCHEMA_NAME = ? AND DIGEST_TEXT NOT LIKE '%performance_schema%'", rs -> {
                    long[] value = result.computeIfAbsent(rs.getString("d"), key -> new long[3]);
                    value[0] += rs.getLong("n");
                    value[1] += rs.getLong("t");
                    value[2] += rs.getLong("r");
                }, SCHEMA);
        return result;
    }

    private static Map<String, long[]> diff(Map<String, long[]> before, Map<String, long[]> after) {
        Map<String, long[]> result = new HashMap<>();
        after.forEach((key, value) -> {
            long[] old = before.getOrDefault(key, new long[3]);
            if (value[0] - old[0] > 0) {
                result.put(key, new long[]{value[0] - old[0], value[1] - old[1], value[2] - old[2]});
            }
        });
        return result;
    }

    private long status(String variable) {
        return Long.parseLong(jdbc.queryForObject("SELECT VARIABLE_VALUE FROM performance_schema.global_status WHERE VARIABLE_NAME = ?",
                String.class, variable));
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }
}
