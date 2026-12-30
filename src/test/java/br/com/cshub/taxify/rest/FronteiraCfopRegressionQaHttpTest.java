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
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CT-12 / CA-07 (Q-02): o relatorio de um mes SEM nenhuma regra com CFOP e igual ao de antes da feature. O mes (extrato com
 * linhas casadas, entradas sem cobranca, devolucao, remessa, uso e consumo, ST retido, nota retificada sem mudar o CFOP, nota
 * cancelada, regras de todos os tipos) foi calculado pelo codigo da master e o JSON, com os UUIDs trocados pela ordem de
 * aparicao, esta em {@code src/test/resources/qa/fronteira-cfop-regression-baseline.json}. Este teste refaz o relatorio e exige
 * o mesmo JSON, campo a campo, memoria de calculo inclusive. Para regerar a linha de base na master:
 * {@code -Dqa.regression.dump=<arquivo>} (ou QA_REGRESSION_DUMP) grava em vez de comparar.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class FronteiraCfopRegressionQaHttpTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 28, 9, 0);
    private static final String BASELINE = "src/test/resources/qa/fronteira-cfop-regression-baseline.json";
    private static final List<String> ADDED_FIELDS = List.of("cfopEfetivo", "cfopEntrada", "cfopOrigem", "cfopOrigemLabel", "cfopRetificado", "cfopTrocas",
            // spec 2026-12-30 (Ajustar ICMS): fields added with null/zero values when nothing is adjusted
            "valorCalculado", "ajuste", "ajustado", "itensAjustados", "selo", "calculoMudou", "ajustes");
    private static final Pattern UUID_PATTERN = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private FronteiraQaHttp http;
    private ReformItSupport it;
    private String company;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(null, json, jdbc, passwordEncoder, NOW, "qarg");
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
            it.removeAll();
        }
    }

    @Test
    void theReportOfAMonthWithoutCfopRulesIsTheSameAsBeforeTheFeature() throws Exception {
        seed();
        Resp report = http.get("/fronteira?companyId=" + company + "&periodo=2026-12", token);
        assertThat(report.status()).as(report.raw()).isEqualTo(200);
        String normalized = normalize(report.raw());
        JsonNode actual = json.readTree(normalized);
        // spec 2026-12-30: only display fields were added - they are there, and with them out the report is the master's
        assertThat(actual.toString()).contains("\"cfopEntrada\"", "\"cfopOrigem\"", "\"cfopRetificado\"", "\"cfopTrocas\"");
        ADDED_FIELDS.forEach(name -> actual.findParents(name).forEach(parent -> ((ObjectNode) parent).remove(name)));
        // spec 2026-12-30: the line's note says the issuer's UF (the entries without a charge already did, and stay)
        actual.get("lines").forEach(line -> { if (line.get("nota") != null && !line.get("nota").isNull()) { ((ObjectNode) line.get("nota")).remove("emitenteUf"); } });
        // the month really exercises the calculation: every treatment the master has shows up
        String all = actual.toString();
        for (String treatment : List.of("SEM_ENCERRAMENTO", "SEM_ANTECIPACAO", "USO_CONSUMO", "ST_RETIDO", "ST", "MERCADORIA")) {
            assertThat(all).as("tratamento " + treatment).contains("\"" + treatment + "\"");
        }
        System.out.println("QA-REGRESSION CARGA_LIQUIDA presente: " + all.contains("\"CARGA_LIQUIDA\""));
        assertThat(actual.get("lines")).hasSizeGreaterThanOrEqualTo(5);
        assertThat(actual.get("semCobranca")).hasSizeGreaterThanOrEqualTo(3);

        String dump = System.getProperty("qa.regression.dump", System.getenv("QA_REGRESSION_DUMP"));
        if (dump != null && !dump.isBlank()) {
            Files.writeString(Path.of(dump), json.writerWithDefaultPrettyPrinter().writeValueAsString(actual), StandardCharsets.UTF_8);
            System.out.println("QA-REGRESSION baseline gravada em " + dump + " (" + normalized.length() + " bytes)");
            return;
        }
        JsonNode expected = json.readTree(Files.readString(Path.of(BASELINE), StandardCharsets.UTF_8));
        assertThat(actual).as("relatorio igual ao da master, campo a campo").isEqualTo(expected);
        // the memory carries no CFOP rule line while no rule has a CFOP
        assertThat(all).doesNotContain("Regra por CFOP");
        System.out.println("QA-REGRESSION relatorio identico a linha de base da master (" + normalized.length() + " bytes)");
    }

    private static String normalize(String raw) {
        Map<String, String> ids = new LinkedHashMap<>();
        Matcher matcher = UUID_PATTERN.matcher(raw);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String id = ids.computeIfAbsent(matcher.group(), key -> "00000000-0000-0000-0000-" + "%012d".formatted(ids.size() + 1));
            matcher.appendReplacement(out, id);
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private void rule(Map<String, Object> fields) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(fields);
        body.put("companyId", company);
        body.put("fundamento", "Exemplo ficticio");
        Resp r = http.post("/fronteira/regras", token, json.writeValueAsString(body));
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
    }

    private void seed() throws Exception {
        String extract = UUID.randomUUID().toString();
        Timestamp at = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, imported_at, imported_by, deleted, created_by,"
                + " created_date) VALUES (?, ?, '2026-12', '0001', ?, 'qa', 0, 'qa', ?)", extract, company, at, at);
        rule(Map.of("kind", "ALIQUOTA_INTERNA", "descricao", "modal", "aliquota", 20.5));
        rule(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18));
        rule(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "850440", "aliquota", 12));
        rule(Map.of("kind", "ST_MVA", "ncm", "3004", "mva", 40));
        rule(Map.of("kind", "AGREGACAO", "ncm", "2204", "agregacao", 30, "regiaoOrigem", "SUL_SUDESTE"));
        rule(Map.of("kind", "SIMPLES_PERCENTUAL", "ncm", "1905", "percentual", 4));
        rule(Map.of("kind", "FORMULA", "descricao", "formula do fornecedor", "cnpjFornecedor", ReformItSupport.cnpj("93333333", "0001"),
                "formula", "valor_produto * 0.1"));
        Map<String, Object> dated = new LinkedHashMap<>(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "7318", "aliquota", 17));
        dated.put("validUntil", "2026-12-15");
        rule(dated);

        // lines of the extract with their notes
        String[][] charged = {
                // number, supplier root, uf, cfop, effective, ncm, vProd, icms, st retido, rectified, day
                {"501", "91111111", "MG", "6102", "6102", "85044010", "1000.00", "70.00", "0", null, "3"},
                {"502", "92222222", "SP", "6102", "6102", "30049099", "800.00", "56.00", "0", null, "4"},
                {"503", "93333333", "MG", "6102", "6102", "85044010", "500.00", "35.00", "0", null, "5"},
                {"504", "94444444", "MG", "6910", "6910", "22041000", "1200.00", "84.00", "0", null, "6"},
                {"505", "95555555", "MG", "6202", "6202", "85044010", "300.00", "21.00", "0", null, "7"},
                {"506", "96666666", "SP", "6556", "6556", "85044010", "900.00", "63.00", "0", null, "8"},
                {"507", "97777777", "SP", "6403", "6403", "30049099", "700.00", "0.00", "40.00", null, "9"},
                {"508", "98888888", "MG", "6102", "6102", "19059090", "400.00", "28.00", "0", "xml/retificado.xml", "10"},
                {"509", "99999999", "MG", "6949", "6949", "73181500", "250.00", "17.50", "0", null, "11"},
        };
        int line = 0;
        for (String[] n : charged) {
            line++;
            String cnpj = ReformItSupport.cnpj(n[1], "0001");
            String doc = note(n[0], cnpj, n[2], n[10], n[9], false);
            item(doc, 1, n[5], n[3], n[4], n[6], n[7], n[8]);
            if (line == 3) {
                item(doc, 2, "30049099", "6102", "6102", "100.00", "7.00", "0"); // multi-item note
            }
            jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                            + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, ?, ?, '12/12/2026', ?, ?, ?, ?, ?, 0, 'qa', ?)",
                    UUID.randomUUID().toString(), extract, line, "R" + line, n[0], n[2], new BigDecimal(n[6]), new BigDecimal("100.00"), cnpj, at);
        }
        // line without XML in Taxify
        jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                        + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, 20, 'R20', '12/12/2026', '599', 'MG', 100.00, 10.00, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), extract, ReformItSupport.cnpj("90000000", "0001"), at);
        // entries without charge: normal, devolution, bonification, a canceled one and one with no CFOP
        String[][] uncharged = {
                {"601", "6102", "85044010", "13", null, "false"},
                {"602", "6202", "85044010", "14", null, "false"},
                {"603", "6910", "7318", "15", null, "false"},
                {"604", "6102", "7318", "16", "xml/retificado.xml", "false"},
                {"605", "6102", "85044010", "17", null, "true"},
                {"606", null, "85044010", "18", null, "false"},
        };
        for (String[] n : uncharged) {
            String doc = note(n[0], ReformItSupport.cnpj("95555555", "0001"), "MG", n[3], n[4], "true".equals(n[5]));
            item(doc, 1, n[2], n[1], n[1], "1000.00", "70.00", "0");
        }
    }

    private String note(String number, String issuerCnpj, String uf, String day, String rectified, boolean canceled) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, rectified_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', ?, 'INBOUND', 'RECIPIENT', ?, ?, 0, ?,"
                        + " ?, ?, 'CNPJ', ?, 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ', 1000, 70, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), company, rectified, canceled ? "CANCELED" : "AUTHORIZED",
                Timestamp.valueOf(LocalDateTime.of(2026, 12, Integer.parseInt(day), 10, 0)), number, "Fornecedor " + number, issuerCnpj, uf);
        return id;
    }

    private void item(String document, int number, String ncm, String cfop, String effective, String amount, String icms, String stRetido) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                        + " goods_origin, icms_rate, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, '0', 7, ?, ?, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, "P-" + number, ncm, cfop, effective, new BigDecimal(amount),
                new BigDecimal(icms), new BigDecimal(stRetido));
    }
}
