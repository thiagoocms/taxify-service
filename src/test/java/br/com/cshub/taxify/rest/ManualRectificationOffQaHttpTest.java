package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.FiscalXmlRectificationScheduler;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA, flag OFF (the production default, TAXIFY_MANUAL_RECTIFICATION_ENABLED=false) over real HTTP: the rule rectification
 * (button, routine) behaves as before, the manual routes refuse writes (404) and read, and a manual field already stored
 * (feature used, then switched off) is NOT undone by the rule button or the routine (MR-RN-16, CA-15, CT-25).
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.manual-rectification.enabled=false", "fiscal-xml.rectification.enabled=true",
        "fiscal-xml.rectification.cron=-"})
class ManualRectificationOffQaHttpTest {

    private static final String BASE = "http://localhost:%d/taxify-service/api/v1";
    private static final LocalDateTime NOW = LocalDateTime.now().withNano(0);
    private static final String SUPPLIER = ReformItSupport.cnpj("91111111", "0001");
    private static final String KEY = "26261291111111000199550010000012341000000013";
    private static final String XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe" versao="4.00"><NFe><infNFe Id="NFe%s" versao="4.00">
              <ide><cUF>26</cUF><nNF>1234</nNF><serie>1</serie><dhEmi>2026-12-15T10:00:00-03:00</dhEmi><idDest>2</idDest></ide>
              <emit><CNPJ>%s</CNPJ><xNome>FORNECEDOR FICTICIO</xNome></emit>
              <det nItem="1"><prod><cProd>TEC-001</cProd><xProd>TECIDO FICTICIO</xProd><NCM>52081200</NCM><CFOP>6101</CFOP><vProd>1000.00</vProd></prod>
                <imposto><ICMS><ICMS00><orig>0</orig><CST>00</CST><vBC>1000.00</vBC><pICMS>12.00</pICMS><vICMS>120.00</vICMS></ICMS00></ICMS></imposto></det>
            </infNFe></NFe></nfeProc>
            """;

    @LocalServerPort
    private int port;
    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private FiscalXmlRectificationScheduler scheduler;

    private final HttpClient http = HttpClient.newHttpClient();
    private ReformItSupport it;
    private String firm;
    private String company;
    private String planId;
    private String admin;
    private final java.util.List<Path> files = new java.util.ArrayList<>();
    private final java.util.List<String> notes = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "qamo");
        it.assumeLocalDatabase();
        firm = it.firm("Escritório QA Off", "ACTIVE");
        company = it.company(firm, "Comércio QA Off Ltda", "11444777000161", null);
        planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                planId, Timestamp.valueOf(NOW), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", planId);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), Timestamp.valueOf(NOW),
                LocalDate.now().minusDays(30), LocalDate.now().plusDays(30), company, planId);
        it.user(firm, "admin", "ADMIN", null);
        admin = it.token("admin");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (it != null) {
            for (String id : notes) {
                jdbc.update("DELETE FROM fiscal_document_manual_rect_fields WHERE document_id = ?", id);
                jdbc.update("DELETE FROM fiscal_document_manual_rect_events WHERE document_id = ?", id);
                jdbc.update("DELETE FROM fiscal_document_manual_rects WHERE document_id = ?", id);
            }
            jdbc.update("DELETE FROM invoice_audit_log WHERE company_id = ?", company);
            jdbc.update("DELETE FROM product_fiscal_rules WHERE company_id = ?", company);
            jdbc.update("DELETE FROM subscriptions WHERE company_id = ?", company);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", planId);
            jdbc.update("DELETE FROM plans WHERE id = ?", planId);
            it.removeAll();
        }
        for (Path p : files) {
            Files.deleteIfExists(p);
        }
    }

    @Test
    void ruleRectificationIsTheOneOfBeforeAndWritesAreRefusedWithTheFeatureOff() throws Exception {
        String note = note(KEY);
        rule("1102", 0);
        JsonNode state = send("GET", route(note), null).json();
        assertThat(state.get("podeEditar").asBoolean()).isFalse();
        assertThat(state.get("motivoNaoEditavel").asText()).isEqualTo("DESLIGADA");
        assertThat(state.get("versao").asLong()).isZero();
        String body = "{\"versao\":0,\"motivo\":\"Motivo qualquer da correção (fictício)\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"CFOP\",\"valor\":\"2101\"}]}";
        for (String[] r : new String[][]{{"PUT", ""}, {"POST", "/desfazer"}, {"POST", "/conflitos"}}) {
            Resp w = send(r[0], route(note) + r[1], body);
            assertThat(w.status).as(r[1]).isEqualTo(404);
            assertThat(w.code()).isEqualTo("error.fiscalXml.manualRectification.disabled");
        }
        assertThat(send("GET", route(note) + "/historico", null).status).isEqualTo(200);

        // the button: exactly the old behavior
        Resp rectify = send("POST", "/integrations/xmls/" + note + "/retificar", null);
        assertThat(rectify.status).as(rectify.text()).isEqualTo(200);
        assertThat(rectify.text()).doesNotContain("(manual)");
        assertThat(effective(note)).isEqualTo("2102");
        String xml = Files.readString(Path.of(pointer(note)));
        assertThat(xml).contains("<CFOP>2102</CFOP>").contains("1 campo(s) ajustado(s)").doesNotContain("manualmente");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ? AND status = 'RECTIFIED'", Integer.class, KEY))
                .isEqualTo(1);
        // routine: nothing new (idempotent) and no manual table ever touched
        String pointer = pointer(note);
        scheduler.rectifyAllCompanies();
        assertThat(pointer(note)).isEqualTo(pointer);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rects WHERE document_id = ?", Integer.class, note)).isZero();
        // the list/produtos carry the new fields as false/0
        JsonNode products = send("GET", "/integrations/xmls/" + note + "/produtos", null).json();
        assertThat(products.get(0).get("retificadoManualmente").asBoolean()).isFalse();
        assertThat(products.get(0).get("conflitoRetificacao").asBoolean()).isFalse();
    }

    @Test
    void aManualFieldStoredBeforeSwitchingOffSurvivesTheRuleButtonAndTheRoutine() throws Exception {
        String key = "26261291111111000199550010000012351000000012";
        String note = note(key);
        String ruleId = rule("1102", 0);
        Timestamp at = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO fiscal_document_manual_rects (document_id, company_id, version, last_modified_date) VALUES (?, ?, 1, ?)", note, company, at);
        jdbc.update("INSERT INTO fiscal_document_manual_rect_fields (id, document_id, company_id, item_number, product_code, field, issued_value,"
                + " manual_value, reason, rule_ack_rule_id, rule_ack_modified_at, deleted, created_by, created_date) VALUES (?, ?, ?, 1, 'TEC-001', 'CFOP',"
                + " '6101', '2101', 'Motivo gravado antes de desligar (fictício)', ?, ?, 0, 'it', ?)", UUID.randomUUID().toString(), note, company,
                ruleId, at, at);
        assertThat(send("POST", "/integrations/xmls/" + note + "/retificar", null).status).isEqualTo(200);
        assertThat(Files.readString(Path.of(pointer(note)))).contains("<CFOP>2101</CFOP>").doesNotContain("<CFOP>2102</CFOP>");
        assertThat(effective(note)).isEqualTo("2101");
        // the routine after a rule change keeps it
        jdbc.update("UPDATE product_fiscal_rules SET cfop_correto = '1556', last_modified_date = ? WHERE id = ?", Timestamp.valueOf(NOW.plusMinutes(5)), ruleId);
        scheduler.rectifyAllCompanies();
        assertThat(effective(note)).isEqualTo("2101");
        assertThat(Files.readString(Path.of(pointer(note)))).contains("<CFOP>2101</CFOP>");
        JsonNode state = send("GET", route(note), null).json();
        assertThat(state.get("podeEditar").asBoolean()).isFalse();
        assertThat(state.get("motivoNaoEditavel").asText()).isEqualTo("DESLIGADA");
        assertThat(state.get("retificadaManualmente").asBoolean()).isTrue();
        assertThat(send("PUT", route(note), "{\"versao\":1,\"motivo\":\"Motivo qualquer da correção\",\"alteracoes\":[]}").status).isEqualTo(404);
    }

    private String rule(String cfop, int days) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO product_fiscal_rules (id, company_id, codigo_produto, cfop_correto, documento_fornecedor, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'TEC-001', ?, ?, 0, 'it', ?)", id, company, cfop, SUPPLIER, Timestamp.valueOf(NOW.minusDays(5 - days)));
        return id;
    }

    private String note(String key) throws Exception {
        Path f = Path.of("target", "qa-fiscal-xml", "qamo-" + UUID.randomUUID() + ".xml").toAbsolutePath();
        Files.createDirectories(f.getParent());
        Files.writeString(f, XML.formatted(key, SUPPLIER), StandardCharsets.UTF_8);
        files.add(f);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " header_destination_type, total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, ?, ?, 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, '1234',"
                        + " 'FORNECEDOR FICTICIO', '" + SUPPLIER + "', 'CNPJ', 'MG', 'Comércio QA Off Ltda', '11444777000161', 'CNPJ',"
                        + " '2', 1000, 120, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), company, key, f.toString(), Timestamp.valueOf(LocalDateTime.of(2026, 12, 15, 10, 0)));
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, 1, 'TEC-001', '52081200', '6101', '6101', 1000, 0, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), id);
        notes.add(id);
        return id;
    }

    private String pointer(String id) {
        return jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, id);
    }

    private String effective(String id) {
        return jdbc.queryForObject("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ? AND item_number = 1", String.class, id);
    }

    private static String route(String id) {
        return "/integrations/xmls/" + id + "/retificacao-manual";
    }

    record Resp(int status, byte[] body, ObjectMapper mapper) {
        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        JsonNode json() {
            return mapper.readTree(body);
        }

        String code() {
            return json().get("code").asText();
        }
    }

    private Resp send(String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE.formatted(port) + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + admin)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        return new Resp(response.statusCode(), response.body(), json);
    }
}
