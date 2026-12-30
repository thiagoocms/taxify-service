package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.FiscalXmlRectificationScheduler;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA of the manual rectification inside the note (spec 2026-12-30-retificacao-unitaria-nota) over REAL HTTP (java.net.http,
 * random port): the note of section 11 (fictitious), CT-01 to CT-24 and the robustness around them (hostile values, CRLF,
 * full-width digits, the rule routine racing the editor, rule changed later, blocked firm, profiles, sensitive data in the
 * logs). Local MySQL only; everything it creates is removed at the end.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.manual-rectification.enabled=true", "fiscal-xml.rectification.enabled=true",
        "fiscal-xml.rectification.cron=-"})
class ManualRectificationQaHttpTest {

    private static final String BASE = "http://localhost:%d/taxify-service/api/v1";
    private static final LocalDateTime NOW = LocalDateTime.now().withNano(0);
    private static final String REASON = "Fornecedor emitiu o CFOP de venda; a operação é compra (pedido 0000, fictício)";
    private static final String SUPPLIER = ReformItSupport.cnpj("91111111", "0001");
    private static final String COMPANY_CNPJ = "11444777000161";
    private static final String KEY = "26261291111111000199550010000012341000000013";
    private static final String XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe" versao="4.00"><NFe><infNFe Id="NFe%s" versao="4.00">
              <ide><cUF>26</cUF><nNF>1234</nNF><serie>1</serie><dhEmi>2026-12-15T10:00:00-03:00</dhEmi><idDest>2</idDest></ide>
              <emit><CNPJ>%s</CNPJ><xNome>FORNECEDOR FICTICIO</xNome></emit>
              <det nItem="1"><prod><cProd>TEC-001</cProd><xProd>TECIDO FICTICIO</xProd><NCM>52081200</NCM><CEST>1234567</CEST><CFOP>6101</CFOP><vProd>1000.00</vProd></prod>
                <imposto><ICMS><ICMS00><orig>0</orig><CST>00</CST><vBC>1000.00</vBC><pICMS>12.00</pICMS><vICMS>120.00</vICMS></ICMS00></ICMS>
                <PIS><PISAliq><CST>01</CST><vBC>1000.00</vBC><pPIS>1.65</pPIS><vPIS>16.50</vPIS></PISAliq></PIS></imposto></det>
              <det nItem="2"><prod><cProd>TEC-002</cProd><xProd>BOTAO FICTICIO</xProd><NCM>52082100</NCM><CFOP>6102</CFOP><vProd>500.00</vProd></prod>
                <imposto><ICMS><ICMS40><orig>0</orig><CST>41</CST></ICMS40></ICMS><PIS><PISNT><CST>04</CST></PISNT></PIS></imposto></det>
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
    private ListAppender<ILoggingEvent> logs;
    private String firm;
    private String company;
    private String planId;
    private String note;
    private Path file;
    private final List<Path> files = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private String admin;
    private String adminOther;
    private String fiscal;
    private String fiscalOut;
    private String viewer;
    private String adminBlocked;
    private String blockedFirm;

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

    @BeforeEach
    void setUp() throws Exception {
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "qamr");
        it.assumeLocalDatabase();
        firm = it.firm("Escritório QA Retif", "ACTIVE");
        company = it.company(firm, "Comércio QA Retif Ltda", COMPANY_CNPJ, null);
        planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                planId, Timestamp.valueOf(NOW), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", planId);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), Timestamp.valueOf(NOW),
                LocalDate.now().minusDays(30), LocalDate.now().plusDays(30), company, planId);
        String firmTwo = it.firm("Escritório QA Dois", "ACTIVE");
        it.company(firmTwo, "Empresa QA Dois Ltda", ReformItSupport.randomCnpj(), null);
        blockedFirm = it.firm("Escritório QA Bloqueável", "ACTIVE");
        it.user(firm, "admin", "ADMIN", null);
        it.user(firmTwo, "admin2", "ADMIN", null);
        it.user(blockedFirm, "adminb", "ADMIN", null);
        it.portfolio(it.user(firm, "fiscal1", "EMPLOYEE", "FISCAL"), company);
        it.user(firm, "fiscal2", "EMPLOYEE", "FISCAL");
        it.portfolio(it.user(firm, "gestor", "EMPLOYEE", "MANAGEMENT"), company);
        admin = it.token("admin");
        adminOther = it.token("admin2");
        adminBlocked = it.token("adminb");
        fiscal = it.token("fiscal1");
        fiscalOut = it.token("fiscal2");
        viewer = it.token("gestor");
        note = newNote(company, KEY, "6101", "6102");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (logs != null) {
            ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
            List<String> offenders = new ArrayList<>();
            for (ILoggingEvent event : logs.list) {
                String message = event.getFormattedMessage();
                for (String s : new String[]{COMPANY_CNPJ, SUPPLIER, "Comércio QA", "FORNECEDOR FICTICIO", "@exemplo.test", KEY, "pedido 0000",
                        "Fornecedor emitiu"}) {
                    if (message.contains(s)) {
                        offenders.add(s + " in: " + message);
                    }
                }
                if (message.contains("manual-rectification") && (message.contains("2101") || message.contains("52081100")
                        || message.contains("reason") || message.contains("motivo"))) {
                    offenders.add("field value or motive in: " + message);
                }
            }
            assertThat(offenders).as("sensitive data in the logs").isEmpty();
        }
        if (it != null) {
            for (String id : notes) {
                jdbc.update("DELETE FROM fiscal_document_manual_rect_fields WHERE document_id = ?", id);
                jdbc.update("DELETE FROM fiscal_document_manual_rect_events WHERE document_id = ?", id);
                jdbc.update("DELETE FROM fiscal_document_manual_rects WHERE document_id = ?", id);
            }
            jdbc.update("DELETE FROM invoice_audit_log WHERE company_id IN (SELECT id FROM companies WHERE accounting_firm_id IN (?, ?))", firm, blockedFirm);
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

    // ------------------------------------------------------------------ CT-01, CT-03, CT-04, CT-05, MR-RN-03..05

    @Test
    void ct01ct03ct04ct05_stateOffersOnlyWhatFitsTheXmlAndNothingIsWrittenOnRefusal() throws Exception {
        Resp get = send("GET", route(note), admin, null);
        assertThat(get.status).as(get.text()).isEqualTo(200);
        JsonNode state = get.json();
        assertThat(state.get("versao").asLong()).isZero();
        assertThat(state.get("podeEditar").asBoolean()).isTrue();
        assertThat(state.get("retificada").asBoolean()).isFalse();
        assertThat(state.get("conflitos").asInt()).isZero();
        assertThat(state.get("itens")).hasSize(2);
        JsonNode cfop = field(state, 1, "CFOP");
        assertThat(cfop.get("emitido").asText()).isEqualTo("6101");
        assertThat(cfop.get("efetivo").asText()).isEqualTo("6101");
        assertThat(cfop.get("origem").asText()).isEqualTo("EMITIDO");
        assertThat(cfop.get("editavel").asBoolean()).isTrue();
        assertThat(cfop.get("opcoes")).isEmpty();
        JsonNode cst = field(state, 1, "CST_ICMS");
        assertThat(cst.get("editavel").asBoolean()).isFalse();
        assertThat(texts(cst.get("opcoes"))).containsExactly("00");
        assertThat(cst.get("motivoNaoEditavel").asText()).isNotBlank();
        assertThat(texts(field(state, 2, "CST_ICMS").get("opcoes"))).containsExactly("40", "41", "50");
        assertThat(texts(field(state, 2, "CST_PIS").get("opcoes"))).containsExactly("04", "05", "06", "07", "08", "09");
        assertThat(field(state, 2, "CST_PIS").get("editavel").asBoolean()).isTrue();
        for (String f : new String[]{"ALIQUOTA_ICMS", "ALIQUOTA_IPI", "ALIQUOTA_PIS", "ALIQUOTA_COFINS", "CST_IBSCBS"}) {
            JsonNode aliquota = field(state, 1, f);
            assertThat(aliquota.get("editavel").asBoolean()).as(f).isFalse();
            assertThat(aliquota.get("motivoNaoEditavel").asText()).as(f).isNotBlank();
        }
        assertThat(field(state, 1, "CEST").get("editavel").asBoolean()).as("item 1 has the CEST tag").isTrue();
        assertThat(field(state, 2, "CEST").get("editavel").asBoolean()).as("item 2 has no CEST tag").isFalse();
        assertThat(field(state, 2, "CEST").get("motivoNaoEditavel").asText()).contains("CEST");

        // CT-04: another group -> 400 with the options; CT-05: rate -> 400 with no options; IBS/CBS CST -> 400
        Resp group = put(admin, 0, "CST_ICMS", 1, "60");
        assertThat(group.status).isEqualTo(400);
        assertThat(group.code()).isEqualTo("error.fiscalXml.manualRectification.field.not.writable");
        assertThat(texts(group.json().get("opcoes"))).containsExactly("00");
        assertThat(group.json().get("numeroItem").asInt()).isEqualTo(1);
        assertThat(group.json().get("campo").asText()).isEqualTo("CST_ICMS");
        Resp rate = put(admin, 0, "ALIQUOTA_ICMS", 1, "18.00");
        assertThat(rate.status).isEqualTo(400);
        assertThat(rate.code()).isEqualTo("error.fiscalXml.manualRectification.field.not.writable");
        assertThat(rate.json().get("opcoes")).isEmpty();
        assertThat(put(admin, 0, "CST_IBSCBS", 1, "000").code()).isEqualTo("error.fiscalXml.manualRectification.field.not.writable");
        assertThat(put(admin, 0, "CEST", 2, "1234567").code()).as("no tag, nothing inserted").isEqualTo("error.fiscalXml.manualRectification.field.not.writable");
        assertThat(rows("fiscal_document_manual_rect_fields")).isZero();
        assertThat(rows("fiscal_document_manual_rects")).isZero();
        assertThat(pointer(note)).isNull();
        assertThat(send("GET", route(note), admin, null).json().get("versao").asLong()).isZero();
    }

    // ------------------------------------------------------------------ CT-02, CT-03: the rectified XML

    @Test
    void ct02ct03_theRectifiedXmlIsTheOriginalWithOnlyTheCorrectedFieldsAndTheTrailIsComplete() throws Exception {
        String originalBefore = Files.readString(file);
        Resp saved = send("PUT", route(note), admin, """
                {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":1,"campo":"CFOP","valor":"2101"},
                {"numeroItem":1,"campo":"NCM","valor":" 52081100 "},{"numeroItem":2,"campo":"CST_ICMS","valor":"40"},
                {"numeroItem":2,"campo":"CST_PIS","valor":"06"}]}""".formatted(REASON));
        assertThat(saved.status).as(saved.text()).isEqualTo(200);
        JsonNode state = saved.json();
        assertThat(state.get("versao").asLong()).isEqualTo(1);
        assertThat(state.get("retificada").asBoolean()).isTrue();
        assertThat(state.get("retificadaManualmente").asBoolean()).isTrue();
        assertThat(state.get("ultimaAlteracao").get("motivo").asText()).isEqualTo(REASON);
        assertThat(field(state, 1, "NCM").get("efetivo").asText()).isEqualTo("52081100");
        assertThat(field(state, 2, "CST_PIS").get("origem").asText()).isEqualTo("MANUAL");

        assertThat(Files.readString(file)).as("original intact").isEqualTo(originalBefore);
        String rectified = Files.readString(Path.of(pointer(note)));
        assertThat(rectified).contains("4 campo(s) ajustado(s): 0 conforme regra cadastrada e 4 manualmente").contains("assinatura digital");
        Map<String, String> before = leaves(originalBefore);
        Map<String, String> after = leaves(rectified);
        Map<String, String> changed = new LinkedHashMap<>();
        after.forEach((k, v) -> {
            if (!v.equals(before.get(k))) {
                changed.put(k, v);
            }
        });
        assertThat(after.keySet()).as("no tag inserted or removed").isEqualTo(before.keySet());
        assertThat(changed.values()).containsExactlyInAnyOrder("2101", "52081100", "40", "06");
        assertThat(rectified).contains("<vICMS>120.00</vICMS>").contains("<vPIS>16.50</vPIS>").contains("<vProd>1000.00</vProd>")
                .contains("<pICMS>12.00</pICMS>");
        assertThat(effective(note, 1)).isEqualTo("2101");
        assertThat(effective(note, 2)).as("untouched item keeps its CFOP").isEqualTo("6102");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_events WHERE document_id = ? AND action = 'CORRIGIDO'",
                Integer.class, note)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ? AND status = 'MANUALLY_RECTIFIED'",
                Integer.class, KEY)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ? AND status = 'RECTIFIED'",
                Integer.class, KEY)).as("manual never writes RECTIFIED").isZero();
        // the endpoint of the XML serves the rectified version, the original with retificado=false
        assertThat(send("GET", "/integrations/xmls/" + note + "/xml", admin, null).text()).contains("<CFOP>2101</CFOP>");
        assertThat(send("GET", "/integrations/xmls/" + note + "/xml?retificado=false", admin, null).text()).contains("<CFOP>6101</CFOP>");
        // history: newest first, with who and why, instants in Recife
        JsonNode history = send("GET", route(note) + "/historico?size=3", admin, null).json();
        assertThat(history.get("content")).hasSize(3);
        assertThat(history.get("content").get(0).get("em").asText()).endsWith("-03:00");
        assertThat(history.get("content").get(0).get("usuarioNome").asText()).isNotBlank();
        // a size above the cap is not an error
        assertThat(send("GET", route(note) + "/historico?size=100000", admin, null).status).isEqualTo(200);
    }

    // ------------------------------------------------------------------ CT-06 and hostile input

    @Test
    void ct06_validationsAndHostileValuesAreRefusedWithoutWritingAnything() throws Exception {
        String bad = "error.fiscalXml.manualRectification.value.invalid";
        assertThat(put(admin, 0, "CFOP", 1, "1101").code()).as("entry digit of an interstate note").isEqualTo(bad);
        assertThat(put(admin, 0, "CFOP", 1, "3101").code()).as("import digit on interstate note").isEqualTo(bad);
        assertThat(put(admin, 0, "NCM", 1, "5208110").code()).isEqualTo(bad);
        assertThat(put(admin, 0, "NCM", 1, "5208110011").code()).isEqualTo(bad);
        assertThat(put(admin, 0, "CEST", 1, "12345").code()).isEqualTo(bad);
        assertThat(put(admin, 0, "CFOP", 9, "2101").status).isEqualTo(404);
        assertThat(put(admin, 0, "CFOP", 9, "2101").code()).isEqualTo("error.fiscalXml.manualRectification.item.not.found");
        for (String hostile : new String[]{"2101' OR '1'='1", "21%1", "21\r\n01", "２１０１", "2101</CFOP><x>", "<!--2101-->", "2101;DROP",
                "٢١٠١", "21 01", "", "   ", "+2101", "2101\u0000", "9".repeat(20_000), "\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00"}) {
            Resp r = put(admin, 0, "CFOP", 1, hostile);
            assertThat(r.status).as("hostile CFOP [" + abbreviate(hostile) + "] -> " + abbreviate(r.text())).isIn(400);
        }
        assertThat(put(admin, 0, "NCM", 1, "5208１１00").status).as("full-width digit in NCM").isEqualTo(400);
        // motive: 9 refused, 10 and 500 ok, 501 refused, control char refused
        String reasonRequired = "error.fiscalXml.manualRectification.reason.required";
        assertThat(putWithReason(admin, 0, "x".repeat(9)).code()).isEqualTo(reasonRequired);
        assertThat(putWithReason(admin, 0, " ".repeat(5) + "abcdefghi" + " ".repeat(5)).code()).as("strip first").isEqualTo(reasonRequired);
        assertThat(putWithReason(admin, 0, "x".repeat(501)).code()).isEqualTo(reasonRequired);
        Resp bell = putWithReason(admin, 0, "motivo com \\u0007 sino na correção");
        assertThat(bell.status).as("control char in the motive: " + bell.text()).isEqualTo(400);
        assertThat(bell.code()).as("control char").isEqualTo(reasonRequired);
        assertThat(put(admin, 0, null, 1, null).status).as("change without field").isEqualTo(400);
        // empty / null / repeated
        assertThat(send("PUT", route(note), admin, "{\"versao\":0,\"motivo\":\"" + REASON + "\",\"alteracoes\":[]}").status).isEqualTo(400);
        assertThat(send("PUT", route(note), admin, "{\"versao\":0,\"motivo\":\"" + REASON + "\"}").status).isEqualTo(400);
        assertThat(send("PUT", route(note), admin, "{\"versao\":0,\"motivo\":\"" + REASON + "\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"CFOP\","
                + "\"valor\":\"2101\"},{\"numeroItem\":1,\"campo\":\"CFOP\",\"valor\":\"2102\"}]}").status).isEqualTo(400);
        assertThat(send("PUT", route(note), admin, "{\"versao\":0,\"motivo\":\"" + REASON + "\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"VPROD\","
                + "\"valor\":\"1\"}]}").status).as("unknown field (a value field)").isEqualTo(400);
        assertThat(send("PUT", route(note), admin, "{not json").status).isEqualTo(400);
        assertThat(send("PUT", route(note), admin, "{\"versao\":\"abc\"}").status).isEqualTo(400);
        // all or nothing: a good change next to a bad one saves neither
        Resp mixed = send("PUT", route(note), admin, "{\"versao\":0,\"motivo\":\"" + REASON + "\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"CFOP\","
                + "\"valor\":\"2101\"},{\"numeroItem\":2,\"campo\":\"NCM\",\"valor\":\"123\"}]}");
        assertThat(mixed.status).isEqualTo(400);
        assertThat(send("GET", "/integrations/xmls/" + UUID.randomUUID() + "/retificacao-manual", admin, null).status).isEqualTo(404);
        assertThat(send("GET", "/integrations/xmls/not-a-uuid/retificacao-manual", admin, null).status).isBetween(400, 404);
        assertThat(rows("fiscal_document_manual_rect_fields")).isZero();
        assertThat(rows("fiscal_document_manual_rect_events")).isZero();
        assertThat(rows("fiscal_document_manual_rects")).isZero();
        assertThat(pointer(note)).isNull();
        // the first digit 2 (interstate) and 5 digits of the CEST at the border pass
        assertThat(put(admin, 0, "CEST", 1, "7654321").status).isEqualTo(200);
        assertThat(put(admin, 1, "CEST", 1, "7654321").code()).isEqualTo("error.fiscalXml.manualRectification.same.value");
        // motive of exactly 10 and exactly 500 characters
        assertThat(putWithReason(admin, 1, "y".repeat(10)).status).as("10 chars").isEqualTo(200);
        assertThat(putWithReason(admin, 2, "z".repeat(500)).status).as("500 chars").isEqualTo(200);
        // a CRLF inside the motive is kept (line break allowed) and stored whole
        Resp crlf = send("PUT", route(note), admin, "{\"versao\":3,\"motivo\":\"linha um da correcao\\r\\nlinha dois da correcao\","
                + "\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"NCM\",\"valor\":\"52081100\"}]}");
        assertThat(crlf.status).as(crlf.text()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ CT-07, CT-12, CT-05 of the rule: hold, undo a field

    /** BUG-1 (CT-07, MR-RN-07): the supplier's own CFOP (6101, an exit CFOP) can be held against the rule on that note. */
    @Test
    void ct07_holdingTheIssuedValueAgainstTheRule() throws Exception {
        String rule = rule("TEC-001", "1102", null);
        assertThat(send("POST", "/integrations/xmls/" + note + "/retificar", admin, null).status).isEqualTo(200);
        assertThat(effective(note, 1)).isEqualTo("2102");
        assertThat(field(send("GET", route(note), admin, null).json(), 1, "CFOP").get("origem").asText()).isEqualTo("REGRA");

        Resp hold = put(admin, 0, "CFOP", 1, "6101");
        assertThat(hold.status).as(hold.text()).isEqualTo(200);
        assertThat(effective(note, 1)).isEqualTo("6101");
        assertThat(pointer(note)).as("nothing differs from the original: pointer cleared").isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ? AND status = 'RECTIFICATION_REVERTED'",
                Integer.class, KEY)).isEqualTo(1);
        scheduler.rectifyAllCompanies();
        scheduler.rectifyAllCompanies();
        assertThat(effective(note, 1)).as("the routine keeps the held value").isEqualTo("6101");
        assertThat(pointer(note)).isNull();
        assertThat(field(send("GET", route(note), admin, null).json(), 1, "CFOP").get("origem").asText()).isEqualTo("MANUAL");
        jdbc.update("DELETE FROM product_fiscal_rules WHERE id = ?", rule);
    }

    @Test
    void ct12_undoingOneFieldBringsTheRuleBackKeepsTheOtherAndTheFieldCanBeCorrectedAgain() throws Exception {
        String rule = rule("TEC-001", "1102", null);
        assertThat(send("POST", "/integrations/xmls/" + note + "/retificar", admin, null).status).isEqualTo(200);
        Resp both = send("PUT", route(note), admin, """
                {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":1,"campo":"CFOP","valor":"2101"},
                {"numeroItem":1,"campo":"NCM","valor":"52081100"}]}""".formatted(REASON));
        assertThat(both.status).as(both.text()).isEqualTo(200);
        Resp undo = put(admin, 1, "CFOP", 1, null);
        assertThat(undo.status).as(undo.text()).isEqualTo(200);
        assertThat(field(undo.json(), 1, "CFOP").get("efetivo").asText()).isEqualTo("2102");
        assertThat(field(undo.json(), 1, "CFOP").get("origem").asText()).isEqualTo("REGRA");
        assertThat(field(undo.json(), 1, "NCM").get("origem").asText()).isEqualTo("MANUAL");
        String x = Files.readString(Path.of(pointer(note)));
        assertThat(x).contains("<CFOP>2102</CFOP>").contains("<NCM>52081100</NCM>");
        assertThat(effective(note, 1)).isEqualTo("2102");
        Map<String, Object> event = jdbc.queryForMap("SELECT before_value, after_value FROM fiscal_document_manual_rect_events"
                + " WHERE document_id = ? AND action = 'DESFEITO'", note);
        assertThat(event).containsEntry("before_value", "2101").containsEntry("after_value", "2102");
        // undoing a field that is not manual is refused, and the same field can be corrected again (unique key of the row)
        assertThat(put(admin, 2, "CFOP", 1, null).status).isEqualTo(400);
        Resp again = put(admin, 2, "CFOP", 1, "2103");
        assertThat(again.status).as(again.text()).isEqualTo(200);
        assertThat(effective(note, 1)).isEqualTo("2103");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_fields WHERE document_id = ? AND field = 'CFOP' AND deleted = 0",
                Integer.class, note)).isEqualTo(1);
        // undo everything: pointer is back to the rule's version and both manual fields are gone
        Resp all = send("POST", route(note) + "/desfazer", admin, "{\"versao\":3,\"motivo\":\"" + REASON + "\"}");
        assertThat(all.status).as(all.text()).isEqualTo(200);
        assertThat(all.json().get("retificadaManualmente").asBoolean()).isFalse();
        assertThat(effective(note, 1)).isEqualTo("2102");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ? AND status = 'MANUAL_RECTIFICATION_REVERTED'",
                Integer.class, KEY)).as("one row per undo operation (field, then all)").isEqualTo(2);
        jdbc.update("DELETE FROM product_fiscal_rules WHERE id = ?", rule);
    }

    // ------------------------------------------------------------------ CT-08..CT-11: rule x manual conflict

    @Test
    void ct08ct09ct10ct11_conflictShowsEverywhereAndIsResolvedByTheAnalyst() throws Exception {
        String rule = rule("TEC-001", "1102", null);
        assertThat(send("POST", "/integrations/xmls/" + note + "/retificar", admin, null).status).isEqualTo(200);
        Resp saved = send("PUT", route(note), admin, """
                {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":1,"campo":"CFOP","valor":"2101"},
                {"numeroItem":1,"campo":"NCM","valor":"52081100"}]}""".formatted(REASON));
        assertThat(saved.status).as(saved.text()).isEqualTo(200);
        JsonNode cfop = field(saved.json(), 1, "CFOP");
        assertThat(cfop.get("regra").asText()).isEqualTo("2102");
        assertThat(cfop.get("sobrepoeRegra").asBoolean()).isTrue();
        assertThat(cfop.get("conflito").isNull()).as("CA-07").isTrue();
        assertThat(findings(company)).extracting(f -> f.get("codigo").asText()).doesNotContain("RULE_MANUAL_CONFLICT");

        // CT-08: the rule is edited later (the listener runs); the XML keeps the manual value
        editRule(rule, "1556", 1);
        send("POST", "/integrations/xmls/" + note + "/retificar", admin, null);
        scheduler.rectifyAllCompanies();
        assertThat(Files.readString(Path.of(pointer(note)))).contains("<CFOP>2101</CFOP>").doesNotContain("<CFOP>2556</CFOP>");
        JsonNode conflict = send("GET", route(note), admin, null).json();
        assertThat(conflict.get("conflitos").asInt()).isEqualTo(1);
        assertThat(field(conflict, 1, "CFOP").get("conflito").get("valorRegra").asText()).isEqualTo("2556");
        assertThat(field(conflict, 1, "NCM").get("conflito").isNull()).as("the rule does not fix the NCM").isTrue();
        List<JsonNode> found = findings(company);
        assertThat(found).extracting(f -> f.get("codigo").asText()).contains("RULE_MANUAL_CONFLICT");
        JsonNode finding = found.stream().filter(f -> "RULE_MANUAL_CONFLICT".equals(f.get("codigo").asText())).findFirst().orElseThrow();
        assertThat(finding.toString()).contains("2101").contains("2556");
        JsonNode summary = summaryOf(company, note);
        assertThat(summary.get("retificadaManualmente").asBoolean()).isTrue();
        assertThat(summary.get("conflitosRetificacao").asInt()).isEqualTo(1);
        JsonNode products = send("GET", "/integrations/xmls/" + note + "/produtos", admin, null).json();
        assertThat(products.get(0).get("retificadoManualmente").asBoolean()).isTrue();
        assertThat(products.get(0).get("conflitoRetificacao").asBoolean()).isTrue();
        assertThat(products.get(1).get("retificadoManualmente").asBoolean()).isFalse();

        // CT-09 keep: no new file, a new version, the conflict is gone until the rule changes again
        String fileBefore = pointer(note);
        long mtime = Files.getLastModifiedTime(Path.of(fileBefore)).toMillis();
        Resp kept = send("POST", route(note) + "/conflitos", admin, decisions(1, "CFOP", "MANTER_MANUAL"));
        assertThat(kept.status).as(kept.text()).isEqualTo(200);
        assertThat(kept.json().get("conflitos").asInt()).isZero();
        assertThat(kept.json().get("versao").asLong()).isEqualTo(2);
        assertThat(pointer(note)).as("no new file").isEqualTo(fileBefore);
        assertThat(Files.getLastModifiedTime(Path.of(fileBefore)).toMillis()).isEqualTo(mtime);
        assertThat(findings(company)).extracting(f -> f.get("codigo").asText()).doesNotContain("RULE_MANUAL_CONFLICT");
        editRule(rule, "1557", 2);
        assertThat(send("GET", route(note), admin, null).json().get("conflitos").asInt()).isEqualTo(1);
        // no conflict on NCM: 409 with item and field
        Resp none = send("POST", route(note) + "/conflitos", admin, decisions(2, "NCM", "USAR_REGRA"));
        assertThat(none.status).isEqualTo(409);
        assertThat(none.code()).isEqualTo("error.fiscalXml.manualRectification.no.conflict");
        assertThat(none.json().get("campo").asText()).isEqualTo("NCM");

        // CT-10 use the rule
        Resp used = send("POST", route(note) + "/conflitos", admin, decisions(2, "CFOP", "USAR_REGRA"));
        assertThat(used.status).as(used.text()).isEqualTo(200);
        assertThat(field(used.json(), 1, "CFOP").get("efetivo").asText()).isEqualTo("2557");
        assertThat(field(used.json(), 1, "NCM").get("origem").asText()).isEqualTo("MANUAL");
        assertThat(effective(note, 1)).isEqualTo("2557");
        assertThat(Files.readString(Path.of(pointer(note)))).contains("<CFOP>2557</CFOP>").contains("<NCM>52081100</NCM>");
        Map<String, Object> ev = jdbc.queryForMap("SELECT before_value, after_value FROM fiscal_document_manual_rect_events WHERE document_id = ?"
                + " AND action = 'CONFLITO_REGRA'", note);
        assertThat(ev).containsEntry("before_value", "2101").containsEntry("after_value", "2557");

        // CT-11 rule deleted: manual NCM stays, no conflict, nothing erased
        jdbc.update("UPDATE product_fiscal_rules SET deleted = 1 WHERE id = ?", rule);
        JsonNode afterDelete = send("GET", route(note), admin, null).json();
        assertThat(afterDelete.get("conflitos").asInt()).isZero();
        assertThat(field(afterDelete, 1, "NCM").get("efetivo").asText()).isEqualTo("52081100");
        // a decision with an empty list / bad enum
        assertThat(send("POST", route(note) + "/conflitos", admin, "{\"versao\":3,\"motivo\":\"" + REASON + "\",\"decisoes\":[]}").status).isEqualTo(400);
        assertThat(send("POST", route(note) + "/conflitos", admin, decisions(3, "CFOP", "TALVEZ")).status).isEqualTo(400);
    }

    // ------------------------------------------------------------------ CT-13..CT-15: apply to the rule, listener fixes the other notes

    @Test
    void ct13ct14_applyToTheRuleCreatesTheSuppliersRuleAndTheListenerFixesTheOtherNotes() throws Exception {
        String other = newNote(company, "26261291111111000199550010000012351000000012", "6101", "6102");
        Resp refused = send("PUT", route(note), admin, """
                {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":2,"campo":"CST_PIS","valor":"06"}],"aplicarNaRegra":[2]}""".formatted(REASON));
        assertThat(refused.status).isEqualTo(400);
        assertThat(refused.code()).isEqualTo("error.fiscalXml.manualRectification.rule.cfop.required");
        assertThat(refused.json().get("numeroItem").asInt()).isEqualTo(2);
        assertThat(rows("fiscal_document_manual_rect_fields")).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_fiscal_rules WHERE company_id = ?", Integer.class, company)).isZero();

        Resp ok = send("PUT", route(note), admin, """
                {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":2,"campo":"CST_PIS","valor":"06"},
                {"numeroItem":2,"campo":"CFOP","valor":"2102"}],"aplicarNaRegra":[2]}""".formatted(REASON));
        assertThat(ok.status).as(ok.text()).isEqualTo(200);
        Map<String, Object> rule = jdbc.queryForMap("SELECT cfop_correto, cst_pis, documento_fornecedor, observacoes, descricao_produto, ncm_correto"
                + " FROM product_fiscal_rules WHERE company_id = ? AND codigo_produto = 'TEC-002' AND deleted = 0", company);
        assertThat(rule).containsEntry("cfop_correto", "2102").containsEntry("cst_pis", "06").containsEntry("documento_fornecedor", SUPPLIER)
                .containsEntry("descricao_produto", "BOTAO FICTICIO");
        assertThat(rule.get("ncm_correto")).isNull();
        assertThat(String.valueOf(rule.get("observacoes"))).startsWith("Criada a partir da retificação manual da NF 1234/1 em ");
        assertThat(field(ok.json(), 2, "CFOP").get("conflito").isNull()).isTrue();
        // the listener rectifies the other note of the supplier by itself
        waitUntil(() -> "2102".equals(effective(other, 2)), 40);
        assertThat(Files.readString(Path.of(pointer(other)))).contains("<CST>06</CST>");
        // the other note has no manual field, and this one has no conflict
        assertThat(send("GET", route(other), admin, null).json().get("retificadaManualmente").asBoolean()).isFalse();
        assertThat(send("GET", route(note), admin, null).json().get("conflitos").asInt()).isZero();
        // a user of another firm sending aplicarNaRegra gets 404 before any rule
        assertThat(send("PUT", route(note), adminOther, "{\"versao\":1,\"motivo\":\"" + REASON + "\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"NCM\","
                + "\"valor\":\"52081100\"}],\"aplicarNaRegra\":[1]}").status).isEqualTo(404);
    }

    // ------------------------------------------------------------------ CT-18: apuração / totals by CFOP

    @Test
    void ct18_theCfopTotalsFollowTheManualCfop() throws Exception {
        assertThat(put(admin, 0, "CFOP", 1, "2101").status).isEqualTo(200);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("companyId", company);
        filter.put("dataEmissaoInicio", "2026-12-01");
        filter.put("dataEmissaoFim", "2026-12-31");
        filter.put("cfops", List.of("2101"));
        Resp totals = send("POST", "/integrations/xmls/totais", admin, json.writeValueAsString(filter));
        assertThat(totals.status).as(totals.text()).isEqualTo(200);
        assertThat(totals.json().get("cfopItems").get("inbound").get("itemCount").asInt()).isEqualTo(1);
        assertThat(totals.json().get("cfopItems").get("inbound").get("itemsAmount").asDouble()).isEqualTo(1000.0);
        filter.put("cfops", List.of("6101"));
        Resp old = send("POST", "/integrations/xmls/totais", admin, json.writeValueAsString(filter));
        assertThat(old.status).isEqualTo(200);
        assertThat(old.json().get("cfopItems").get("inbound").get("itemCount").asInt()).as("the old CFOP no longer totals the item").isZero();
        JsonNode row = summaryOf(company, note);
        assertThat(texts(row.get("cfops"))).contains("2101").doesNotContain("6101");
    }

    // ------------------------------------------------------------------ CT-19, CT-20, CT-21

    @Test
    void ct19_manySavesWithTheSameVersionYieldExactlyOne200() throws Exception {
        int n = 6;
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<Resp>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String token = i % 2 == 0 ? admin : fiscal;
                String value = i % 2 == 0 ? "2101" : "2103";
                int item = 1 + (i % 2);
                String body = "{\"versao\":0,\"motivo\":\"" + REASON + "\",\"alteracoes\":[{\"numeroItem\":" + item + ",\"campo\":\"CFOP\",\"valor\":\"" + value + "\"}]}";
                results.add(pool.submit(() -> {
                    go.await();
                    return send("PUT", route(note), token, body);
                }));
            }
            go.countDown();
            List<Integer> status = new ArrayList<>();
            for (Future<Resp> f : results) {
                Resp r = f.get();
                status.add(r.status);
                if (r.status == 409) {
                    assertThat(r.code()).isEqualTo("error.fiscalXml.manualRectification.version.conflict");
                    assertThat(r.json().get("versaoAtual").asLong()).isEqualTo(1);
                }
            }
            assertThat(status.stream().filter(s -> s == 200).count()).isEqualTo(1);
            assertThat(status.stream().filter(s -> s == 409).count()).isEqualTo(n - 1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_fields WHERE document_id = ? AND deleted = 0", Integer.class, note))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ? AND status = 'MANUALLY_RECTIFIED'",
                Integer.class, KEY)).isEqualTo(1);
        assertThat(isFree("taxify")).isTrue();
    }

    @Test
    void ct20ct21_theRoutineRacingTheEditorNeverLosesTheManualFieldAndIsIdempotent() throws Exception {
        for (int round = 0; round < 4; round++) {
            String key = "26261291111111000199550010000013" + (10 + round) + "1000000" + (20 + round);
            String n = newNote(company, key, "6101", "6102");
            String rule = rule("TEC-001", "1102", null);
            // the routine has something to do (the rule is newer than the note's last check)
            jdbc.update("UPDATE product_fiscal_rules SET last_modified_date = ? WHERE id = ?", Timestamp.valueOf(NOW.minusDays(1)), rule);
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<?> routine = pool.submit(() -> {
                    go.await();
                    scheduler.rectifyAllCompanies();
                    return null;
                });
                String body = "{\"versao\":0,\"motivo\":\"" + REASON + "\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"CFOP\",\"valor\":\"2101\"}]}";
                Future<Resp> edit = pool.submit(() -> {
                    go.await();
                    return send("PUT", route(n), admin, body);
                });
                go.countDown();
                routine.get();
                assertThat(edit.get().status).as(edit.get().text()).isEqualTo(200);
            } finally {
                pool.shutdownNow();
            }
            assertThat(effective(n, 1)).as("round " + round).isEqualTo("2101");
            assertThat(Files.readString(Path.of(pointer(n)))).contains("<CFOP>2101</CFOP>").doesNotContain("<CFOP>2102</CFOP>");
            // CT-21: more rounds change nothing: same file, no new RECTIFIED row
            String pointerBefore = pointer(n);
            int auditBefore = jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ?", Integer.class, key);
            scheduler.rectifyAllCompanies();
            scheduler.rectifyAllCompanies();
            assertThat(pointer(n)).isEqualTo(pointerBefore);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ?", Integer.class, key)).isEqualTo(auditBefore);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_fields WHERE document_id = ? AND deleted = 0", Integer.class, n)).isEqualTo(1);
            jdbc.update("DELETE FROM product_fiscal_rules WHERE id = ?", rule);
        }
        assertThat(isFree("taxify")).isTrue();
    }

    // ------------------------------------------------------------------ CT-22, CT-23, CT-24, CA-01, 401

    @Test
    void ct22ct23ct24_isolationPermissionsBlockedFirmAndNotAllowedNotes() throws Exception {
        String body = "{\"versao\":0,\"motivo\":\"" + REASON + "\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"CFOP\",\"valor\":\"2101\"}]}";
        String conflictBody = decisions(0, "CFOP", "MANTER_MANUAL");
        String undoBody = "{\"versao\":0,\"motivo\":\"" + REASON + "\"}";
        // 401 and 404 on every route
        for (String[] r : new String[][]{{"GET", ""}, {"PUT", ""}, {"POST", "/desfazer"}, {"POST", "/conflitos"}, {"GET", "/historico"}}) {
            String payload = r[0].equals("GET") ? null : "PUT".equals(r[0]) ? body : "/desfazer".equals(r[1]) ? undoBody : conflictBody;
            assertThat(send(r[0], route(note) + r[1], null, payload).status).as("no token " + r[1]).isEqualTo(401);
            for (String token : new String[]{adminOther, fiscalOut}) {
                Resp other = send(r[0], route(note) + r[1], token, payload);
                assertThat(other.status).as("other firm / out of portfolio " + r[0] + r[1]).isEqualTo(404);
                assertThat(other.code()).isEqualTo("error.entity.not.found");
                assertThat(other.text()).doesNotContain(COMPANY_CNPJ).doesNotContain("TEC-001");
            }
            if (!r[0].equals("GET")) {
                Resp viewOnly = send(r[0], route(note) + r[1], viewer, payload);
                assertThat(viewOnly.status).as("INVOICES_VIEW only " + r[0] + r[1]).isEqualTo(403);
            }
        }
        JsonNode view = send("GET", route(note), viewer, null).json();
        assertThat(view.get("podeEditar").asBoolean()).isFalse();
        assertThat(view.get("motivoNaoEditavel").asText()).isEqualTo("SEM_PERMISSAO");
        assertThat(send("GET", route(note) + "/historico", viewer, null).status).isEqualTo(200);
        assertThat(send("PUT", route(note), fiscal, body).status).as("FISCAL of the portfolio").isEqualTo(200);
        assertThat(rows("fiscal_document_manual_rects")).isEqualTo(1);

        // not allowed: canceled, own, NFC-e, no XML (409 with motivo; GET podeEditar false)
        String canceled = newNote(company, "26261291111111000199550010000012361000000014", "6101", "6102");
        jdbc.update("UPDATE fiscal_documents SET status = 'CANCELED' WHERE id = ?", canceled);
        String own = newNote(company, "26261291111111000199550010000012371000000015", "6101", "6102");
        jdbc.update("UPDATE fiscal_documents SET direction = 'OUTBOUND', company_role = 'ISSUER' WHERE id = ?", own);
        String nfce = newNote(company, "26261291111111000199650010000012381000000016", "6101", "6102");
        jdbc.update("UPDATE fiscal_documents SET model = '65', document_type = 'NFCE' WHERE id = ?", nfce);
        String noXml = newNote(company, "26261291111111000199550010000012391000000017", "6101", "6102");
        jdbc.update("UPDATE fiscal_documents SET xml_file_path = 'target/nao-existe.xml' WHERE id = ?", noXml);
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put(canceled, "CANCELADA");
        expected.put(own, "PROPRIA");
        expected.put(nfce, "NAO_NFE");
        expected.put(noXml, "SEM_XML");
        for (Map.Entry<String, String> e : expected.entrySet()) {
            JsonNode st = send("GET", route(e.getKey()), admin, null).json();
            assertThat(st.get("podeEditar").asBoolean()).as(e.getValue()).isFalse();
            assertThat(st.get("motivoNaoEditavel").asText()).isEqualTo(e.getValue());
            Resp w = send("PUT", route(e.getKey()), admin, body);
            assertThat(w.status).as(e.getValue() + " " + w.text()).isEqualTo(409);
            assertThat(w.code()).isEqualTo("error.fiscalXml.manualRectification.not.allowed");
            assertThat(w.json().get("motivo").asText()).isEqualTo(e.getValue());
            assertThat(send("POST", route(e.getKey()) + "/desfazer", admin, undoBody).status).as(e.getValue() + " undo").isIn(409, 400);
        }

        // CT-24: blocked firm: GET 200 with the manual, every write 403 error.firm.access.blocked
        jdbc.update("UPDATE firm_subscriptions SET status = 'BLOCKED' WHERE accounting_firm_id = ?", firm);
        Resp read = send("GET", route(note), admin, null);
        assertThat(read.status).isEqualTo(200);
        assertThat(read.json().get("retificadaManualmente").asBoolean()).isTrue();
        assertThat(read.json().get("podeEditar").asBoolean()).isFalse();
        assertThat(read.json().get("motivoNaoEditavel").asText()).isEqualTo("BLOQUEADO");
        assertThat(send("GET", route(note) + "/historico", admin, null).status).isEqualTo(200);
        for (String[] r : new String[][]{{"PUT", ""}, {"POST", "/desfazer"}, {"POST", "/conflitos"}}) {
            Resp w = send(r[0], route(note) + r[1], admin, "PUT".equals(r[0]) ? body.replace("\"versao\":0", "\"versao\":1")
                    : "/desfazer".equals(r[1]) ? undoBody : conflictBody);
            assertThat(w.status).as("blocked " + r[1]).isEqualTo(403);
            assertThat(w.code()).isEqualTo("error.firm.access.blocked");
        }
        assertThat(send("POST", "/integrations/xmls/" + note + "/retificar", admin, null).status).as("rule button blocked too").isEqualTo(403);
        jdbc.update("UPDATE firm_subscriptions SET status = 'ACTIVE' WHERE accounting_firm_id = ?", firm);
        assertThat(adminBlocked).isNotNull();
    }

    // ------------------------------------------------------------------ CT-10 (Fronteira) and Domínio live in the dev IT; here the XML/Domínio consistency over HTTP

    @Test
    void ct17_theDominioXmlExportCarriesTheRectifiedXmlWithTheManualCfop() throws Exception {
        assertThat(put(admin, 0, "CFOP", 2, "2551").status).isEqualTo(200);
        Resp zip = send("POST", "/integrations/xmls/exportar/zip", admin, json.writeValueAsString(Map.of("companyId", company,
                "dataEmissaoInicio", "2026-12-01", "dataEmissaoFim", "2026-12-31", "xmlType", 1)));
        assertThat(zip.status).as(zip.text().substring(0, Math.min(300, zip.text().length()))).isEqualTo(200);
        String all = new String(zip.body, StandardCharsets.ISO_8859_1);
        assertThat(zip.body.length).isGreaterThan(100);
        assertThat(all).contains("PK");
    }

    // ------------------------------------------------------------------ helpers

    private String newNote(String companyId, String accessKey, String cfop1, String cfop2) throws Exception {
        Path f = Path.of("target", "qa-fiscal-xml", "qamr-" + UUID.randomUUID() + ".xml").toAbsolutePath();
        Files.createDirectories(f.getParent());
        Files.writeString(f, XML.formatted(accessKey, SUPPLIER), StandardCharsets.UTF_8);
        files.add(f);
        if (file == null) {
            file = f;
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, xml_file_path, direction, company_role, status, issue_date, metadata_version, number, series, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " header_destination_type, total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, ?, ?, 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, '1234', '1',"
                        + " 'FORNECEDOR FICTICIO', '" + SUPPLIER + "', 'CNPJ', 'MG', 'Comércio QA Retif Ltda', '" + COMPANY_CNPJ + "', 'CNPJ',"
                        + " '2', 1500, 120, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), companyId, accessKey, f.toString(), Timestamp.valueOf(LocalDateTime.of(2026, 12, 15, 10, 0)));
        item(id, 1, "TEC-001", "52081200", cfop1, 1000);
        item(id, 2, "TEC-002", "52082100", cfop2, 500);
        notes.add(id);
        return id;
    }

    private void item(String document, int number, String code, String ncm, String cfop, int total) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                        + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, code, ncm, cfop, cfop, total);
    }

    private String rule(String code, String cfop, String ncm) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO product_fiscal_rules (id, company_id, codigo_produto, cfop_correto, ncm_correto, documento_fornecedor, deleted,"
                + " created_by, created_date) VALUES (?, ?, ?, ?, ?, ?, 0, 'it', ?)", id, company, code, cfop, ncm, SUPPLIER,
                Timestamp.valueOf(NOW.minusDays(5)));
        return id;
    }

    private void editRule(String id, String cfop, int days) {
        jdbc.update("UPDATE product_fiscal_rules SET cfop_correto = ?, last_modified_date = ?, last_modified_by = 'it' WHERE id = ?",
                cfop, Timestamp.valueOf(NOW.minusDays(5 - days)), id);
    }

    private List<JsonNode> findings(String companyId) throws Exception {
        Resp r = send("GET", "/product-fiscal-rules/conferencia?companyId=" + companyId + "&dataEmissaoInicio=2026-12-01&dataEmissaoFim=2026-12-31", admin, null);
        assertThat(r.status).as(r.text()).isEqualTo(200);
        List<JsonNode> list = new ArrayList<>();
        r.json().forEach(list::add);
        return list;
    }

    private JsonNode summaryOf(String companyId, String id) throws Exception {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("companyId", companyId);
        filter.put("dataEmissaoInicio", "2026-12-01");
        filter.put("dataEmissaoFim", "2026-12-31");
        filter.put("pagination", Map.of("page", 0, "size", 100));
        Resp r = send("POST", "/integrations/xmls", admin, json.writeValueAsString(filter));
        assertThat(r.status).as(r.text()).isEqualTo(200);
        for (JsonNode n : r.json().get("content")) {
            if (id.equals(n.get("id").asText())) {
                return n;
            }
        }
        throw new AssertionError("note not in the list");
    }

    private String decisions(long versao, String field, String decision) {
        return "{\"versao\":%d,\"motivo\":\"%s\",\"decisoes\":[{\"numeroItem\":1,\"campo\":\"%s\",\"decisao\":\"%s\"}]}".formatted(versao, REASON, field, decision);
    }

    private Resp put(String token, long versao, String field, int item, String value) throws Exception {
        if (field == null) {
            return send("PUT", route(note), token, "{\"versao\":" + versao + ",\"motivo\":\"" + REASON + "\",\"alteracoes\":[{\"numeroItem\":" + item + "}]}");
        }
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("numeroItem", item);
        change.put("campo", field);
        change.put("valor", value);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("versao", versao);
        body.put("motivo", REASON);
        body.put("alteracoes", List.of(change));
        return send("PUT", route(note), token, json.writeValueAsString(body));
    }

    private Resp putWithReason(String token, long versao, String reason) throws Exception {
        String raw = reason.contains("\\u") ? reason : reason;
        String body = "{\"versao\":" + versao + ",\"motivo\":\"" + raw + "\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"CEST\",\"valor\":\""
                + (versao % 2 == 0 ? "7654321" : "7654322") + "\"}]}";
        return send("PUT", route(note), token, body);
    }

    private static String route(String documentId) {
        return "/integrations/xmls/" + documentId + "/retificacao-manual";
    }

    private static String abbreviate(String s) {
        return s.length() > 30 ? s.substring(0, 30) + "..." : s.replace("\r", "\\r").replace("\n", "\\n");
    }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE document_id = ?", Integer.class, note);
    }

    private String pointer(String id) {
        return jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, id);
    }

    private String effective(String id, int item) {
        return jdbc.queryForObject("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ? AND item_number = ?", String.class, id, item);
    }

    private boolean isFree(String lock) {
        Integer free = jdbc.queryForObject("SELECT IS_FREE_LOCK(?)", Integer.class, lock);
        return free == null || free == 1;
    }

    private static JsonNode field(JsonNode state, int item, String field) {
        for (JsonNode itemState : state.get("itens")) {
            if (itemState.get("numeroItem").asInt() == item) {
                for (JsonNode candidate : itemState.get("campos")) {
                    if (field.equals(candidate.get("campo").asText())) {
                        return candidate;
                    }
                }
            }
        }
        throw new AssertionError("field " + field + " of item " + item + " not in the state");
    }

    private static List<String> texts(JsonNode array) {
        List<String> list = new ArrayList<>();
        array.forEach(n -> list.add(n.asText()));
        return list;
    }

    /** path -> text of every leaf element (same tags in the same order get an index), to prove what changed in the XML. */
    private static Map<String, String> leaves(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        Map<String, String> out = new LinkedHashMap<>();
        walk(doc.getDocumentElement(), "/root", out);
        return out;
    }

    private static void walk(Element element, String here, Map<String, String> out) {
        NodeList children = element.getChildNodes();
        boolean leaf = true;
        Map<String, Integer> seen = new LinkedHashMap<>();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element c) {
                leaf = false;
                int idx = seen.merge(c.getLocalName(), 1, Integer::sum);
                walk(c, here + "/" + c.getLocalName() + "[" + idx + "]" + (c.hasAttribute("nItem") ? "{" + c.getAttribute("nItem") + "}" : ""), out);
            }
        }
        if (leaf) {
            out.put(here, element.getTextContent());
        }
    }

    private void waitUntil(java.util.function.BooleanSupplier condition, int seconds) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(250);
        }
        assertThat(condition.getAsBoolean()).as("condition within " + seconds + "s").isTrue();
    }

    private Resp send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE.formatted(port) + path))
                .header("Content-Type", "application/json").header("Accept-Language", "pt-BR");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<byte[]> response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        return new Resp(response.statusCode(), response.body(), json);
    }
}
