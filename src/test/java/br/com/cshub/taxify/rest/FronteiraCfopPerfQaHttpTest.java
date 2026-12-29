package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.rest.FronteiraQaHttp.Resp;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Q-04 (FR-CF-27): o tempo da busca "Ver itens que a regra pega" e do relatorio numa empresa grande - 2.000 notas e 20.000
 * itens no mes (1.000 casadas com linhas do extrato, 1.000 entradas sem cobranca), massa ficticia gerada aqui. Meta: busca
 * abaixo de 3 s, igual a abertura do relatorio. Mede p50/p95 de 12 chamadas. Rode num banco proprio (DB_NAME=taxify_perf) com QA_PERF=1.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class FronteiraCfopPerfQaHttpTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 28, 9, 0);
    private static final int NOTES = 2_000;
    private static final int ITEMS_PER_NOTE = 10;

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private ReformItSupport it;
    private FronteiraQaHttp http;
    private String company;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue("1".equals(System.getenv("QA_PERF")) || Boolean.getBoolean("qa.perf"),
                "massa de 20.000 itens: so com QA_PERF=1 (ou -Dqa.perf=true)");
        it = new ReformItSupport(null, json, jdbc, passwordEncoder, NOW, "qapf");
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).as("JDBC URL").startsWith("jdbc:mysql://localhost:");
        System.out.println("QA-JDBC-URL " + url.replaceAll("\\?.*", ""));
        http = new FronteiraQaHttp(port, json);
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        company = it.company(firm, "Comércio Exemplo Ltda", "11222333000181", null);
        it.user(firm, "admin", "ADMIN", null);
        token = http.token(it, "admin");
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            jdbc.update("DELETE n FROM efisco_extract_notes n JOIN efisco_extracts e ON e.id = n.extract_id WHERE e.company_id = ?", company);
            jdbc.update("DELETE FROM efisco_extracts WHERE company_id = ?", company);
            jdbc.update("DELETE FROM fronteira_rules WHERE company_id = ?", company);
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", company);
            jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ?", company);
            it.removeAll();
        }
    }

    @Test
    void searchAndReportOfALargeCompanyStayUnderTheTarget() throws Exception {
        String extract = UUID.randomUUID().toString();
        Timestamp at = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, imported_at, imported_by, deleted, created_by,"
                + " created_date) VALUES (?, ?, '2026-12', '0001', ?, 'qa', 0, 'qa', ?)", extract, company, at, at);
        post("/fronteira/regras", Map.of("companyId", company, "kind", "ALIQUOTA_INTERNA", "descricao", "modal", "aliquota", 20.5, "fundamento", "x"));
        post("/fronteira/regras", Map.of("companyId", company, "kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18,
                "cfops", List.of("2102", "2910"), "fundamento", "x"));
        post("/fronteira/regras", Map.of("companyId", company, "kind", "FORMULA", "descricao", "f", "formula", "valor_produto * 0.1",
                "cfops", List.of("2556"), "fundamento", "x"));

        String[] cfops = {"6102", "6910", "6101", "6202", "6556", "6403", "6949"};
        String[] ncms = {"85044010", "30049099", "22041000", "73181500", "19059090"};
        List<Object[]> documents = new ArrayList<>();
        List<Object[]> items = new ArrayList<>();
        List<Object[]> lines = new ArrayList<>();
        for (int n = 1; n <= NOTES; n++) {
            String id = UUID.randomUUID().toString();
            String cnpj = ReformItSupport.cnpj("9" + "%07d".formatted(n % 400), "0001");
            documents.add(new Object[]{id, at, company, "AUTHORIZED", Timestamp.valueOf(LocalDateTime.of(2026, 12, 1 + (n % 28), n % 24, n % 60)),
                    String.valueOf(n), "Fornecedor " + (n % 400), cnpj, n % 3 == 0 ? "SP" : "MG"});
            for (int k = 1; k <= ITEMS_PER_NOTE; k++) {
                String cfop = cfops[(n + k) % cfops.length];
                items.add(new Object[]{UUID.randomUUID().toString(), id, k, "P-" + k, ncms[(n * 3 + k) % ncms.length], cfop, cfop,
                        new BigDecimal("100.00")});
            }
            if (n <= NOTES / 2) {
                lines.add(new Object[]{UUID.randomUUID().toString(), extract, n, "R" + n, String.valueOf(n), new BigDecimal("1000.00"),
                        new BigDecimal("100.00"), cnpj, at});
            }
        }
        jdbc.batchUpdate("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', 'INBOUND', 'RECIPIENT', ?, ?, 0, ?, ?, ?, 'CNPJ', ?,"
                + " 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ', 1000, 70, 0, 0, 0, 0)", documents);
        jdbc.batchUpdate("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                + " goods_origin, icms_rate, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, '0', 7, 7, 0, 0, 0, 0)", items);
        jdbc.batchUpdate("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, ?, ?, '12/12/2026', ?, 'MG', ?, ?, ?, 0, 'qa', ?)", lines);
        System.out.println("QA-PERF massa: " + NOTES + " notas, " + items.size() + " itens, " + lines.size() + " linhas do extrato");

        String url = "/fronteira/regras/itens?companyId=" + company + "&periodo=2026-12&size=50";
        String body = json.writeValueAsString(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "cfops", List.of("2102", "2910")));
        Resp warm = http.post(url, token, body);
        assertThat(warm.status()).as(warm.raw()).isEqualTo(200);
        JsonNode first = warm.body();
        System.out.println("QA-PERF busca: " + first.get("totalItens") + " itens em " + first.get("totalNotas") + " notas, " + first.get("cfopsDoMes").size() + " CFOPs do mes");

        List<Long> search = new ArrayList<>();
        List<Long> report = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            long t = System.nanoTime();
            Resp s = http.post(url, token, body);
            search.add((System.nanoTime() - t) / 1_000_000);
            assertThat(s.status()).isEqualTo(200);
            assertThat(s.body().get("totalItens")).isEqualTo(first.get("totalItens"));
            t = System.nanoTime();
            Resp r = http.get("/fronteira?companyId=" + company + "&periodo=2026-12", token);
            report.add((System.nanoTime() - t) / 1_000_000);
            assertThat(r.status()).isEqualTo(200);
        }
        System.out.println("QA-PERF busca ms p50=" + percentile(search, 50) + " p95=" + percentile(search, 95) + " max=" + Collections.max(search) + " todas=" + search);
        System.out.println("QA-PERF relatorio ms p50=" + percentile(report, 50) + " p95=" + percentile(report, 95) + " max=" + Collections.max(report) + " todas=" + report);
        assertThat(percentile(search, 95)).as("meta FR-CF-27: busca < 3 s").isLessThan(3_000);
    }

    private void post(String path, Map<String, Object> body) throws Exception {
        Resp r = http.post(path, token, json.writeValueAsString(body));
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
    }

    private static long percentile(List<Long> values, int p) {
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(p / 100.0 * sorted.size()) - 1));
    }
}
