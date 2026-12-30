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
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Fronteira PE: the supplier's UF as a cut of the report, a criterion of the rule and a suggestion of "Ver itens que a regra pega"
 * (spec 2026-12-30, CT-08, CT-09, CT-11, CT-14, CT-16, CT-17). Fictitious data, removed at the end.
 */
@TaxifySpringBootTest
class FronteiraUfIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);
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
    private String b;
    private String z;
    private String admin;
    private String adminE2;
    private String adminZ;
    private String rnNote;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "ituf");
        it.assumeLocalDatabase();

        String e1 = it.firm("Escritório Exemplo", "ACTIVE");
        a = it.company(e1, "Comércio Exemplo Ltda", "11222333000181", null);
        LocalDateTime dec = LocalDateTime.of(2026, 12, 3, 10, 0);
        item(note(a, "1", dec, "MG"), 1, "85044010", "6102");
        item(note(a, "2", dec.plusDays(1), "MG"), 1, "85044010", "6102");
        rnNote = note(a, "3", dec.plusDays(2), "RN");
        item(rnNote, 1, "85044010", "6102");
        item(note(a, "4", dec.plusDays(3), "BA"), 1, "85044010", "6102");
        // CT-15: month turn, Recife time
        item(note(a, "10", LocalDateTime.of(2026, 12, 31, 23, 30), "MG"), 1, "30049099", "6102");
        item(note(a, "11", LocalDateTime.of(2027, 1, 1, 0, 10), "MG"), 1, "30049099", "6102");

        String e2 = it.firm("Escritório Dois", "ACTIVE");
        b = it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String zFirm = it.firm("Escritório Bloqueado", "BLOCKED");
        z = it.company(zFirm, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);
        item(note(z, "1", dec, "MG"), 1, "85044010", "6102");

        it.user(e1, "admin", "ADMIN", null);
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(zFirm, "admin.z", "ADMIN", null);
        admin = it.token("admin");
        adminE2 = it.token("admin.e2");
        adminZ = it.token("admin.z");
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            jdbc.update("DELETE FROM fronteira_rules WHERE company_id IN (?, ?, ?)", a, b, z);
            it.removeAll();
        }
    }

    /** CT-09: the entries without a charge of RN; CA-05/CT-11: the rest of the report doesn't change. */
    @Test
    void theUfCutKeepsTheRestOfTheReportAsItIs() throws Exception {
        JsonNode whole = report(a, "2026-12", null, admin);
        assertThat(whole.get("cfopFilter").isNull()).isTrue();
        JsonNode cut = report(a, "2026-12", "ufs=rn,MG,MG", admin);

        assertThat(cut.get("cfopFilter").get("ufs").toString()).isEqualTo("[\"MG\",\"RN\"]");
        assertThat(cut.get("cfopFilter").get("cfops")).isEmpty();
        assertThat(cut.get("cfopFilter").get("matchingUncharged")).hasSize(4);
        assertThat(cut.get("cfopFilter").get("totals").get("unchargedCount").asInt()).isEqualTo(4);
        assertThat(report(a, "2026-12", "ufs=RN", admin).get("cfopFilter").get("matchingUncharged")).hasSize(1);
        assertThat(report(a, "2026-12", "ufs=RN", admin).get("cfopFilter").get("matchingUncharged").get(0).asText()).isEqualTo(rnNote);
        assertThat(report(a, "2026-12", "ufs=RN&cfops=6102", admin).get("cfopFilter").get("matchingUncharged")).hasSize(1);
        assertThat(report(a, "2026-12", "ufs=RN&cfops=6949", admin).get("cfopFilter").get("matchingUncharged")).isEmpty();
        // CT-15: the month's limits
        assertThat(report(a, "2026-12", "ufs=MG", admin).get("cfopFilter").get("matchingUncharged")).hasSize(3);

        ((ObjectNode) cut).remove("cfopFilter");
        ((ObjectNode) whole).remove("cfopFilter");
        assertThat(cut).isEqualTo(whole);
    }

    /** CT-06 of the spec's CA-06. */
    @Test
    void anInvalidUfIs400WithTheValueAtTheTop() throws Exception {
        MvcResult result = it.call(get(FRONTEIRA).param("companyId", a).param("periodo", "2026-12").param("ufs", "XX"), admin);
        assertThat(ReformItSupport.status(result)).isEqualTo(400);
        assertThat(it.code(result)).isEqualTo("error.ufFilter.invalid");
        assertThat(it.body(result).get("value").asText()).isEqualTo("XX");
        assertThat(it.body(result).get("message").asText()).isEqualTo("UF XX inválida no filtro - use a sigla do estado (ex.: MG).");
    }

    /** CT-08 over HTTP. */
    @Test
    void theRuleKeepsTheNormalizedUfs() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(Map.of("companyId", a, "kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18));
        body.put("ufs", List.of("mg", "MG", " rn "));
        JsonNode saved = it.ok(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), admin);
        assertThat(saved.get("ufs").toString()).isEqualTo("[\"MG\",\"RN\"]");
        assertThat(jdbc.queryForObject("SELECT ufs FROM fronteira_rules WHERE id = ?", String.class, saved.get("id").asText())).isEqualTo("MG,RN");

        body.put("ufs", List.of());
        JsonNode without = it.ok(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), admin);
        assertThat(without.get("ufs")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT ufs FROM fronteira_rules WHERE id = ?", String.class, without.get("id").asText())).isNull();

        body.remove("ufs");
        JsonNode omitted = it.ok(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), admin);
        assertThat(omitted.get("ufs")).isEmpty();

        body.put("ufs", List.of("XX"));
        MvcResult invalid = it.call(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), admin);
        assertThat(ReformItSupport.status(invalid)).isEqualTo(400);
        assertThat(it.code(invalid)).isEqualTo("error.fronteira.rule.invalid");
        assertThat(it.body(invalid).get("message").asText()).contains("UF XX inválida - use a sigla do estado (ex.: MG).");
    }

    /** CT-14, and R-03: the search uses the very predicate of the calculation. */
    @Test
    void theSearchHonorsTheUfsAndSuggestsTheMonthsOnes() throws Exception {
        JsonNode all = search(a, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504"));
        assertThat(all.get("totalItens").asInt()).isEqualTo(4);
        assertThat(all.get("ufsDoMes").toString()).isEqualTo("[{\"uf\":\"MG\",\"itens\":2},{\"uf\":\"BA\",\"itens\":1},{\"uf\":\"RN\",\"itens\":1}]");

        JsonNode ba = search(a, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "ufs", List.of("ba")));
        assertThat(ba.get("totalItens").asInt()).isEqualTo(1);
        assertThat(ba.get("itens").get(0).get("uf").asText()).isEqualTo("BA");
        // the suggestion ignores the UF the draft already has
        assertThat(ba.get("ufsDoMes")).hasSize(3);
        // and the CFOP suggestions respect it
        assertThat(ba.get("cfopsDoMes")).hasSize(2);

        MvcResult invalid = it.call(post(ITEMS).param("companyId", a).param("periodo", "2026-12").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "ufs", List.of("XX")))), admin);
        assertThat(ReformItSupport.status(invalid)).isEqualTo(400);
        assertThat(it.code(invalid)).isEqualTo("error.fronteira.rule.invalid");
    }

    /** CT-16. */
    @Test
    void anotherFirmIs404() throws Exception {
        assertThat(ReformItSupport.status(it.call(get(FRONTEIRA).param("companyId", b).param("ufs", "MG"), admin))).isEqualTo(404);
        assertThat(ReformItSupport.status(it.call(get(FRONTEIRA).param("companyId", a).param("ufs", "MG"), adminE2))).isEqualTo(404);
        assertThat(ReformItSupport.status(it.call(post(ITEMS).param("companyId", a).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "ALIQUOTA_INTERNA", "ufs", List.of("MG")))), adminE2))).isEqualTo(404);
    }

    /** CT-17. */
    @Test
    void aBlockedFirmCanFilterAndSearchButNotSave() throws Exception {
        assertThat(ReformItSupport.status(it.call(get(FRONTEIRA).param("companyId", z).param("periodo", "2026-12").param("ufs", "MG"), adminZ)))
                .isEqualTo(200);
        MvcResult search = it.call(post(ITEMS).param("companyId", z).param("periodo", "2026-12").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "ufs", List.of("MG")))), adminZ);
        assertThat(ReformItSupport.status(search)).isEqualTo(200);
        MvcResult save = it.call(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("companyId", z, "kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "ufs", List.of("MG")))), adminZ);
        assertThat(ReformItSupport.status(save)).isEqualTo(403);
        assertThat(it.code(save)).isEqualTo("error.firm.access.blocked");
    }

    // ================================================================== helpers

    private JsonNode report(String company, String period, String query, String token) throws Exception {
        var request = get(FRONTEIRA).param("companyId", company).param("periodo", period);
        if (query != null) {
            for (String pair : query.split("&")) {
                String[] kv = pair.split("=", 2);
                request = request.param(kv[0], kv[1]);
            }
        }
        return it.ok(request, token);
    }

    private JsonNode search(String company, Map<String, Object> rule) throws Exception {
        return it.ok(post(ITEMS).param("companyId", company).param("periodo", "2026-12").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(rule)), admin);
    }

    private String note(String company, String number, LocalDateTime issuedAt, String uf) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, ?,"
                        + " 'Fornecedor Exemplo Ltda', '11222333000181', 'CNPJ', ?, 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ',"
                        + " 1000, 70, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), company, Timestamp.valueOf(issuedAt), number, uf);
        return id;
    }

    private void item(String document, int number, String ncm, String cfop) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                        + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, "P-" + number, ncm, cfop, cfop, new BigDecimal("1000.00"),
                new BigDecimal("70.00"));
    }
}
