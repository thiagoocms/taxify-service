package br.com.cshub.taxify.rest;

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

/** QA CT-26: fixed clock at 01/01/2027 02:30 UTC (31/12/2026 23:30 in Recife), over real HTTP. Fictitious data, local MySQL only. */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(ManualRectificationTimezoneQaHttpTest.FixedClock.class)
@TestPropertySource(properties = {"taxify.manual-rectification.enabled=true", "fiscal-xml.rectification.enabled=true",
        "fiscal-xml.rectification.cron=-"})
class ManualRectificationTimezoneQaHttpTest {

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
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "qamt");
        it.assumeLocalDatabase();
        firm = it.firm("Escritório QA Off", "ACTIVE");
        company = it.company(firm, "Comércio QA Off Ltda", "11444777000161", null);
        planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                planId, Timestamp.valueOf(NOW), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", planId);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), Timestamp.valueOf(NOW),
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 3, 1), company, planId);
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
    void ct26_aCorrectionAt2330OfDecember31InRecifeIsShownInRecifeStoredInUtcAndStaysInTheDecemberPeriod() throws Exception {
        String note = note(KEY);
        Resp saved = send("PUT", route(note), "{\"versao\":0,\"motivo\":\"Correção feita na virada do ano (fictício)\","
                + "\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"CFOP\",\"valor\":\"2101\"}]}");
        assertThat(saved.status).as(saved.text()).isEqualTo(200);
        JsonNode cfop = saved.json().get("itens").get(0).get("campos").get(0);
        assertThat(cfop.get("campo").asText()).isEqualTo("CFOP");
        // corrigidoEm comes from the JPA auditing (JVM default zone wall clock, read as UTC like the column, not the Clock bean):
        // shown with the Recife offset, around the audit's now (so it holds in a UTC container and in a Recife-zone dev machine)
        java.time.OffsetDateTime shown = java.time.OffsetDateTime.parse(cfop.get("corrigidoEm").asText());
        assertThat(shown.getOffset().getTotalSeconds()).isEqualTo(-3 * 3600);
        assertThat(java.time.Duration.between(shown.toInstant(), LocalDateTime.now().toInstant(java.time.ZoneOffset.UTC)).abs()).isLessThan(java.time.Duration.ofMinutes(5));
        JsonNode history = send("GET", route(note) + "/historico", null).json().get("content").get(0);
        assertThat(history.get("em").asText()).isEqualTo("2026-12-31T23:30:00-03:00");
        // the database keeps the audit instant in UTC (01/01/2027 02:30), as the rest of the audit
        assertThat(jdbc.queryForObject("SELECT created_at FROM fiscal_document_manual_rect_events WHERE document_id = ?", Timestamp.class, note)
                .toLocalDateTime()).isEqualTo(LocalDateTime.of(2027, 1, 1, 2, 30));
        assertThat(Files.readString(Path.of(pointer(note)))).containsPattern("Retificado por taxify em \\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2} - 1 campo");
        // the period is the emission's: the note is still in December 2026 and not in January 2027
        assertThat(inPeriod(note, "2026-12-01", "2026-12-31")).isTrue();
        assertThat(inPeriod(note, "2027-01-01", "2027-01-31")).isFalse();
    }

    private boolean inPeriod(String note, String from, String to) throws Exception {
        Resp r = send("POST", "/integrations/xmls", "{\"companyId\":\"" + company + "\",\"dataEmissaoInicio\":\"" + from
                + "\",\"dataEmissaoFim\":\"" + to + "\",\"pagination\":{\"page\":0,\"size\":100}}");
        assertThat(r.status).as(r.text()).isEqualTo(200);
        for (JsonNode n : r.json().get("content")) {
            if (note.equals(n.get("id").asText())) {
                return true;
            }
        }
        return false;
    }

    @org.springframework.boot.test.context.TestConfiguration
    static class FixedClock {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        java.time.Clock fixedClock() {
            return java.time.Clock.fixed(java.time.Instant.parse("2027-01-01T02:30:00Z"), java.time.ZoneId.of("America/Recife"));
        }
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
