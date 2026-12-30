package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Fronteira PE: CFOP as a criterion of the rule and "Ver itens que a regra pega" (spec 2026-12-28, CT-15 to CT-21, CA-01, CA-02,
 * CA-13, CA-14). Fictitious data (MG suppliers to PE entries), removed at the end.
 */
@TaxifySpringBootTest
class FronteiraRuleCfopIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 28, 9, 0);
    private static final String FRONTEIRA = BASE + "/fronteira";
    private static final String ITEMS = FRONTEIRA + "/regras/itens";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private ReformItSupport it;
    private String a;
    private String a2;
    private String a3;
    private String b;
    private String z;
    private String admin;
    private String fiscal1;
    private String adminE2;
    private String adminZ;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itfc");
        it.assumeLocalDatabase();

        String e1 = it.firm("Escritório Exemplo", "ACTIVE");
        a = it.company(e1, "Comércio Exemplo Ltda", "11222333000181", null);
        a2 = it.company(e1, "Outra Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        a3 = it.company(e1, "Terceira Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        LocalDateTime dec = LocalDateTime.of(2026, 12, 3, 10, 0);
        String n1 = note(a, "AUTHORIZED", "1", dec);
        item(n1, 1, "85044010", "6102");
        item(n1, 2, "85044010", "6910");
        String n2 = note(a, "AUTHORIZED", "2", dec.plusDays(1));
        item(n2, 1, "85044010", "6202");
        String n3 = note(a, "AUTHORIZED", "3", dec.plusDays(2));
        item(n3, 1, "30049099", "6102");
        String canceled = note(a, "CANCELED", "4", dec.plusDays(3));
        item(canceled, 1, "85044010", "6102");
        // CT-17: month turn, Recife time
        item(note(a2, "AUTHORIZED", "10", LocalDateTime.of(2026, 12, 31, 23, 30)), 1, "85044010", "6102");
        item(note(a2, "AUTHORIZED", "11", LocalDateTime.of(2027, 1, 1, 0, 10)), 1, "85044010", "6102");
        // CT-18: 250 items that match
        String big = note(a3, "AUTHORIZED", "20", dec);
        for (int number = 1; number <= 250; number++) {
            item(big, number, "95030099", "6102");
        }

        String e2 = it.firm("Escritório Dois", "ACTIVE");
        b = it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String zFirm = it.firm("Escritório Bloqueado", "BLOCKED");
        z = it.company(zFirm, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);
        item(note(z, "AUTHORIZED", "1", dec), 1, "85044010", "6102");

        it.user(e1, "admin", "ADMIN", null);
        String fiscal = it.user(e1, "fiscal1", "EMPLOYEE", "FISCAL");
        it.portfolio(fiscal, a);
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(zFirm, "admin.z", "ADMIN", null);
        admin = it.token("admin");
        fiscal1 = it.token("fiscal1");
        adminE2 = it.token("admin.e2");
        adminZ = it.token("admin.z");
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            jdbc.update("DELETE FROM fronteira_rules WHERE company_id IN (?, ?, ?, ?, ?)", a, a2, a3, b, z);
            it.removeAll();
        }
    }

    // ================================================================== B-03

    /** CT-15 (and CT-21: the canceled note that matches is left out). */
    @Test
    void withoutCfopTheItemsOfTheNcmAndTheMonthsCfops() throws Exception {
        JsonNode result = search(a, "2026-12", Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504"), null, null, admin);

        assertThat(result.get("periodo").asText()).isEqualTo("2026-12");
        assertThat(result.get("totalItens").asInt()).isEqualTo(3);
        assertThat(result.get("totalNotas").asInt()).isEqualTo(2);
        assertThat(result.get("itensSemEfeito").asInt()).isEqualTo(1);
        List<String> cfops = new ArrayList<>();
        result.get("cfopsDoMes").forEach(count -> {
            assertThat(count.get("itens").asInt()).isEqualTo(1);
            cfops.add(count.get("cfop").asText() + ":" + count.get("tipo").asText());
        });
        assertThat(cfops).containsExactly("2102:ENTRADA", "2202:ENTRADA", "2910:ENTRADA", "6102:FORNECEDOR", "6202:FORNECEDOR",
                "6910:FORNECEDOR");
        JsonNode first = result.get("itens").get(0);
        assertThat(first.get("numero").asText()).isEqualTo("1");
        assertThat(first.get("numeroItem").asInt()).isEqualTo(1);
        assertThat(first.get("cfopFornecedor").asText()).isEqualTo("6102");
        assertThat(first.get("cfopEntrada").asText()).isEqualTo("2102");
        assertThat(first.get("retificada").asBoolean()).isFalse();
        assertThat(first.get("linhaExtrato").isNull()).isTrue();
        assertThat(first.get("valorProduto").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(result.get("itens").get(1).get("numeroItem").asInt()).isEqualTo(2);
        JsonNode devolution = result.get("itens").get(2);
        assertThat(devolution.get("tratamentoAtual").asText()).isEqualTo("SEM_ANTECIPACAO");
        assertThat(devolution.get("semEfeito").asBoolean()).isTrue();
    }

    /** CT-16, and the CFOP is the same one the calculation compares (the supplier's, the effective or the entry). */
    @Test
    void withACfopOnlyTheItemsThatHaveIt() throws Exception {
        JsonNode byEntry = search(a, "2026-12", Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "cfops", List.of("2.910")), null, null, admin);
        assertThat(byEntry.get("totalItens").asInt()).isEqualTo(1);
        assertThat(byEntry.get("itens").get(0).get("cfopFornecedor").asText()).isEqualTo("6910");
        // the suggestions ignore the CFOP the draft already has
        assertThat(byEntry.get("cfopsDoMes").size()).isEqualTo(6);
        JsonNode bySupplier = search(a, "2026-12", Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "cfops", List.of("6910")), null, null, admin);
        assertThat(bySupplier.get("totalItens").asInt()).isEqualTo(1);
    }

    /** Spec 2026-12-30 CT-08: the rectified item says so, and so does the chip of the CFOP it was rectified to. */
    @Test
    void theItemRectifiedToAnotherCfopIsMarkedAndItsChipCountsIt() throws Exception {
        jdbc.update("UPDATE fiscal_documents SET rectified_file_path = 'rect/exemplo.xml' WHERE company_id = ? AND number = '3'", a);
        jdbc.update("UPDATE fiscal_document_items SET effective_cfop = '2551' WHERE document_id IN"
                + " (SELECT id FROM fiscal_documents WHERE company_id = ? AND number = '3')", a);

        JsonNode result = search(a, "2026-12", Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "3004"), null, null, admin);

        JsonNode item = result.get("itens").get(0);
        assertThat(item.get("cfopRetificado").asBoolean()).isTrue();
        assertThat(item.get("cfopOrigem").asText()).isEqualTo("RECTIFIED");
        assertThat(item.get("cfopOrigemLabel").asText()).isEqualTo("retificado");
        assertThat(item.get("cfopFornecedor").asText()).isEqualTo("6102");
        assertThat(item.get("cfopEntrada").asText()).isEqualTo("2551");
        Map<String, Integer> rectified = new LinkedHashMap<>();
        result.get("cfopsDoMes").forEach(count -> rectified.put(count.get("cfop").asText(), count.get("itensRetificados").asInt()));
        assertThat(rectified).containsEntry("2551", 1).containsEntry("6102", 0);
        JsonNode plain = search(a, "2026-12", Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504"), null, null, admin).get("itens").get(0);
        assertThat(plain.get("cfopRetificado").asBoolean()).isFalse();
        assertThat(plain.get("cfopOrigem").asText()).isEqualTo("SUPPLIER");
    }

    /** CT-17: same limits as the report. */
    @Test
    void theMonthTurnUsesTheReportsLimits() throws Exception {
        JsonNode december = search(a2, "2026-12", Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504"), null, null, admin);
        assertThat(december.get("totalItens").asInt()).isEqualTo(1);
        assertThat(december.get("itens").get(0).get("numero").asText()).isEqualTo("10");
    }

    /** CT-18. */
    @Test
    void pagingWithTotalsOfAllAndTheMaximumSize() throws Exception {
        Map<String, Object> rule = Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "9503");
        JsonNode page = search(a3, "2026-12", rule, 2, 100, admin);
        assertThat(page.get("totalItens").asInt()).isEqualTo(250);
        assertThat(page.get("itens")).hasSize(50);
        assertThat(page.get("itens").get(0).get("numeroItem").asInt()).isEqualTo(201);
        assertThat(search(a3, "2026-12", rule, 0, 500, admin).get("itens")).hasSize(200);
        assertThat(search(a3, "2026-12", rule, null, null, admin).get("size").asInt()).isEqualTo(50);
    }

    /** CT-19 and CA-13. */
    @Test
    void anotherFirmOrOutsideThePortfolioIs404() throws Exception {
        assertThat(ReformItSupport.status(call(b, admin))).isEqualTo(404); // another firm's company
        assertThat(ReformItSupport.status(call(a, adminE2))).isEqualTo(404);
        assertThat(ReformItSupport.status(call(a2, fiscal1))).isEqualTo(404);
        assertThat(ReformItSupport.status(call(a, fiscal1))).isEqualTo(200);
    }

    /** CT-20 and CA-14: reading works in a blocked firm, writing doesn't. */
    @Test
    void aBlockedFirmCanSearchButNotSave() throws Exception {
        JsonNode result = search(z, "2026-12", Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504"), null, null, adminZ);
        assertThat(result.get("totalItens").asInt()).isEqualTo(1);
        MvcResult save = it.call(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("companyId", z, "kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18))), adminZ);
        assertThat(ReformItSupport.status(save)).isEqualTo(403);
        assertThat(it.code(save)).isEqualTo("error.firm.access.blocked");
    }

    // ================================================================== B-01

    /** CA-01 and CA-02, CT-09 and CT-13 over HTTP. */
    @Test
    void theRuleKeepsTheNormalizedCfops() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(Map.of("companyId", a, "kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18));
        body.put("cfops", List.of("2.102", "6102", "6102"));
        JsonNode saved = it.ok(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), admin);
        assertThat(saved.get("cfops").toString()).isEqualTo("[\"2102\",\"6102\"]");
        assertThat(jdbc.queryForObject("SELECT cfops FROM fronteira_rules WHERE id = ?", String.class, saved.get("id").asText()))
                .isEqualTo("2102,6102");

        body.put("cfops", List.of());
        JsonNode without = it.ok(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), admin);
        assertThat(without.get("cfops")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT cfops FROM fronteira_rules WHERE id = ?", String.class, without.get("id").asText())).isNull();

        body.put("cfops", List.of("610"));
        MvcResult invalid = it.call(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), admin);
        assertThat(ReformItSupport.status(invalid)).isEqualTo(400);
        assertThat(it.code(invalid)).isEqualTo("error.fronteira.rule.invalid");
        assertThat(it.body(invalid).get("message").asText()).contains("CFOP 610 inválido - use 4 dígitos (ex.: 6102).");

        Map<String, Object> st = new LinkedHashMap<>(Map.of("companyId", a, "kind", "ST_MVA", "mva", 40));
        st.put("cfops", List.of("2403"));
        MvcResult onlyCfop = it.call(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(st)), admin);
        assertThat(ReformItSupport.status(onlyCfop)).isEqualTo(400);
        assertThat(it.body(onlyCfop).get("message").asText()).contains("Uma regra de ST precisa de NCM, CEST ou código do produto.");

        assertThat(it.ok(get(FRONTEIRA + "/regras").param("companyId", a), admin).toString()).contains("\"cfops\":[\"2102\",\"6102\"]");
    }

    // ================================================================== helpers

    private MvcResult call(String company, String token) throws Exception {
        return it.call(post(ITEMS).param("companyId", company).param("periodo", "2026-12").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504"))), token);
    }

    private JsonNode search(String company, String period, Map<String, Object> rule, Integer page, Integer size, String token) throws Exception {
        var request = post(ITEMS).param("companyId", company).param("periodo", period).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(rule));
        if (page != null) {
            request = request.param("page", String.valueOf(page));
        }
        if (size != null) {
            request = request.param("size", String.valueOf(size));
        }
        return it.ok(request, token);
    }

    private String note(String company, String status, String number, LocalDateTime issuedAt) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', 'INBOUND', 'RECIPIENT', ?, ?, 0, ?,"
                        + " 'Fornecedor Exemplo Ltda', '11222333000181', 'CNPJ', 'MG', 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ',"
                        + " 1000, 70, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), company, status, Timestamp.valueOf(issuedAt), number);
        return id;
    }

    private void item(String document, int number, String ncm, String cfop) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                        + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, "P-" + number, ncm, cfop, cfop, new BigDecimal("1000.00"),
                new BigDecimal("70.00"));
    }
}
