package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Manual rectification inside the note (spec 2026-12-30): save, undo, history, isolation between firms, permission, blocked
 * firm, rule rectification that never undoes the manual value, the audit trail and two users at once (CT-01, CT-10 to CT-12,
 * CT-19 to CT-23). The note is the one of section 11, fictitious, on a local file under target/. Only on the local MySQL.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.manual-rectification.enabled=true", "taxify.dominio-export.enabled=true",
        "taxify.dominio-export.xml-mirror-enabled=true"})
class ManualRectificationIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.now().withNano(0);
    private static final String REASON = "Fornecedor emitiu o CFOP de saída; nota corrigida pelo escritório (fictício)";
    private static final String SUPPLIER = ReformItSupport.cnpj("91111111", "0001");
    private static final String FRONTEIRA = BASE + "/fronteira";
    private static final String KEY = "35240112345678000199550010000000011000000010";
    private static final String XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe"><NFe><infNFe Id="NFe%s" versao="4.00">
              <ide><idDest>2</idDest></ide>
              <det nItem="1"><prod><cProd>TEC-001</cProd><NCM>52081200</NCM><CFOP>6101</CFOP><vProd>1000.00</vProd></prod>
                <imposto><ICMS><ICMS00><orig>0</orig><CST>00</CST><vBC>1000.00</vBC><pICMS>12.00</pICMS><vICMS>120.00</vICMS></ICMS00></ICMS></imposto></det>
              <det nItem="2"><prod><cProd>TEC-002</cProd><NCM>52082100</NCM><CFOP>2102</CFOP><vProd>500.00</vProd></prod>
                <imposto><ICMS><ICMS40><orig>0</orig><CST>41</CST></ICMS40></ICMS></imposto></det>
            </infNFe></NFe></nfeProc>
            """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private ReformItSupport it;
    private String company;
    private String blockedCompany;
    private String note;
    private String blockedNote;
    private Path file;
    private String admin;
    private String adminOtherFirm;
    private String fiscal;
    private String fiscalOutOfPortfolio;
    private String adminBlocked;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itmr");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        company = it.company(firm, "Comércio Exemplo Ltda", "11444777000161", null);
        String firmTwo = it.firm("Escritório Dois", "ACTIVE");
        it.company(firmTwo, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String blockedFirm = it.firm("Escritório Bloqueado", "BLOCKED");
        blockedCompany = it.company(blockedFirm, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);
        it.user(firm, "admin", "ADMIN", null);
        it.user(firmTwo, "admin.dois", "ADMIN", null);
        it.user(blockedFirm, "admin.bloq", "ADMIN", null);
        it.portfolio(it.user(firm, "fiscal1", "EMPLOYEE", "FISCAL"), company);
        it.user(firm, "fiscal2", "EMPLOYEE", "FISCAL");
        admin = it.token("admin");
        adminOtherFirm = it.token("admin.dois");
        adminBlocked = it.token("admin.bloq");
        fiscal = it.token("fiscal1");
        fiscalOutOfPortfolio = it.token("fiscal2");

        file = Path.of("target", "qa-fiscal-xml", "retif-unit-" + UUID.randomUUID() + ".xml").toAbsolutePath();
        Files.createDirectories(file.getParent());
        Files.writeString(file, XML.formatted(KEY), StandardCharsets.UTF_8);
        note = note(company, KEY, file.toString());
        blockedNote = note(blockedCompany, "35240112345678000199550010000000022000000020", file.toString());
    }

    @AfterEach
    void tearDown() throws IOException {
        if (it != null) {
            for (String id : new String[]{note, blockedNote}) {
                jdbc.update("DELETE FROM fiscal_document_manual_rect_fields WHERE document_id = ?", id);
                jdbc.update("DELETE FROM fiscal_document_manual_rect_events WHERE document_id = ?", id);
                jdbc.update("DELETE FROM fiscal_document_manual_rects WHERE document_id = ?", id);
            }
            it.removeAll();
        }
        if (file != null) {
            Files.deleteIfExists(file);
        }
    }

    // ------------------------------------------------------------------ CT-01, CT-03, CT-11, CT-12

    @Test
    void saveWritesTheRectifiedXmlAndTheTrailAndUndoBringsTheOriginalBack() throws Exception {
        JsonNode state = ok(get(route(note)), admin);
        assertThat(state.get("podeEditar").asBoolean()).isTrue();
        assertThat(state.get("versao").asLong()).isZero();
        assertThat(state.get("itens")).hasSize(2);

        JsonNode saved = ok(put(route(note)), admin, """
                {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":1,"campo":"CFOP","valor":"2101"}]}""".formatted(REASON));

        assertThat(saved.get("versao").asLong()).isEqualTo(1);
        assertThat(saved.get("retificadaManualmente").asBoolean()).isTrue();
        JsonNode cfop = field(saved, 1, "CFOP");
        assertThat(cfop.get("emitido").asText()).isEqualTo("6101");
        assertThat(cfop.get("efetivo").asText()).isEqualTo("2101");
        assertThat(cfop.get("origem").asText()).isEqualTo("MANUAL");
        assertThat(cfop.get("corrigidoEm").asText()).endsWith("-03:00");
        // the rectified file has the manual value and the original is untouched (CT-03)
        String rectified = Files.readString(Path.of(jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, note)));
        assertThat(rectified).contains("<CFOP>2101</CFOP>").contains("<vICMS>120.00</vICMS>");
        assertThat(Files.readString(file)).contains("<CFOP>6101</CFOP>");
        assertThat(jdbc.queryForObject("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ? AND item_number = 1", String.class, note))
                .isEqualTo("2101");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = ? AND status = 'MANUALLY_RECTIFIED'",
                Integer.class, KEY)).isEqualTo(1);
        // the history keeps who, what and why
        JsonNode history = ok(get(route(note) + "/historico"), admin).get("content");
        assertThat(history).hasSize(1);
        assertThat(history.get(0).get("campo").asText()).isEqualTo("CFOP");
        assertThat(history.get(0).get("valorAntes").asText()).isEqualTo("6101");
        assertThat(history.get(0).get("valorDepois").asText()).isEqualTo("2101");
        assertThat(history.get(0).get("motivo").asText()).isEqualTo(REASON);

        // the same version again is stale (CT-19)
        MvcResult stale = call(put(route(note)), admin, """
                {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":2,"campo":"CFOP","valor":"2102"}]}""".formatted(REASON));
        assertThat(ReformItSupport.status(stale)).isEqualTo(409);
        assertThat(it.body(stale).get("code").asText()).isEqualTo("error.fiscalXml.manualRectification.version.conflict");
        assertThat(it.body(stale).get("versaoAtual").asLong()).isEqualTo(1);

        // CT-12: undo everything: the original comes back
        JsonNode undone = ok(post(route(note) + "/desfazer"), admin, """
                {"versao":1,"motivo":"%s"}""".formatted(REASON));
        assertThat(undone.get("retificadaManualmente").asBoolean()).isFalse();
        assertThat(field(undone, 1, "CFOP").get("efetivo").asText()).isEqualTo("6101");
        assertThat(jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, note)).isNull();
        assertThat(jdbc.queryForObject("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ? AND item_number = 1", String.class, note))
                .isEqualTo("6101");
    }

    // ------------------------------------------------------------------ CT-04, CT-06: validation

    @Test
    void invalidSavesAreRejectedAndChangeNothing() throws Exception {
        assertThat(rejected(admin, "{\"versao\":0,\"motivo\":\"curto\",\"alteracoes\":[{\"numeroItem\":1,\"campo\":\"CFOP\",\"valor\":\"2101\"}]}"))
                .isEqualTo(400);
        assertThat(rejected(admin, change(1, "CFOP", "1101"))).as("first digit of an interstate note").isEqualTo(400);
        assertThat(rejected(admin, change(1, "CFOP", "6101"))).as("same value as the issued one").isEqualTo(400);
        assertThat(rejected(admin, change(1, "ALIQUOTA_ICMS", "18.00"))).as("phase 1: rates are read-only").isEqualTo(400);
        assertThat(rejected(admin, change(1, "CST_ICMS", "10"))).as("CST outside the group of the item").isBetween(400, 422);
        assertThat(rejected(admin, change(9, "CFOP", "2101"))).as("item that does not exist").isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_fields WHERE document_id = ?", Integer.class, note)).isZero();
        assertThat(jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, note)).isNull();
    }

    // ------------------------------------------------------------------ CT-22 to CT-25: access

    @Test
    void theNoteOfAnotherFirmIsNotFoundAndTheFiscalOutOfThePortfolioToo() throws Exception {
        for (String token : new String[]{adminOtherFirm, fiscalOutOfPortfolio}) {
            MvcResult read = call(get(route(note)), token);
            assertThat(ReformItSupport.status(read)).isEqualTo(404);
            assertThat(it.code(read)).isEqualTo("error.entity.not.found");
            MvcResult write = call(put(route(note)), token, change(1, "CFOP", "2101"));
            assertThat(ReformItSupport.status(write)).isEqualTo(404);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rects WHERE document_id = ?", Integer.class, note)).isZero();
    }

    @Test
    void theFiscalOfThePortfolioSavesAndTheBlockedFirmOnlyReads() throws Exception {
        assertThat(ReformItSupport.status(call(put(route(note)), fiscal, change(1, "CFOP", "2101")))).isEqualTo(200);

        assertThat(ReformItSupport.status(call(get(route(blockedNote)), adminBlocked))).isEqualTo(200);
        MvcResult blocked = call(put(route(blockedNote)), adminBlocked, change(1, "CFOP", "2101"));
        assertThat(ReformItSupport.status(blocked)).isEqualTo(403);
        assertThat(it.code(blocked)).isEqualTo("error.firm.access.blocked");
    }

    // ------------------------------------------------------------------ CT-10: a rectification by rules never undoes the manual value

    @Test
    void theRuleRectificationOfTheNoteKeepsTheManualValueOnTheXml() throws Exception {
        ok(put(route(note)), admin, change(1, "CFOP", "2101"));
        String ruleId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO product_fiscal_rules (id, company_id, codigo_produto, cfop_correto, documento_fornecedor, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'TEC-001', '1556', '" + SUPPLIER + "', 0, 'it', ?)", ruleId, company, Timestamp.valueOf(NOW));
        try {
            ok(post(BASE + "/integrations/xmls/" + note + "/retificar"), admin);
            String rectified = Files.readString(Path.of(jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, note)));
            assertThat(rectified).contains("<CFOP>2101</CFOP>").doesNotContain("<CFOP>2556</CFOP>");
        } finally {
            jdbc.update("DELETE FROM product_fiscal_rules WHERE id = ?", ruleId);
        }
    }

    // ------------------------------------------------------------------ CT-19, CT-20: two users at once

    @Test
    void twoSavesWithTheSameVersionAtOnceYieldOne200AndOne409() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int item = 1; item <= 2; item++) {
                String body = change(item, "CFOP", item == 1 ? "2101" : "2103");
                Callable<Integer> save = () -> {
                    start.await();
                    return ReformItSupport.status(call(put(route(note)), admin, body));
                };
                results.add(pool.submit(save));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT version FROM fiscal_document_manual_rects WHERE document_id = ?", Long.class, note)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_fields WHERE document_id = ? AND deleted = 0", Integer.class, note))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ MR-RN-32: the trail is system-only

    @Test
    void theManualStatusesCannotBeWrittenThroughTheAuditLogApi() throws Exception {
        String body = "{\"externalInvoiceKey\":\"" + KEY + "\",\"companyId\":\"" + company + "\",\"status\":\"MANUALLY_RECTIFIED\",\"notes\":\"x\"}";
        MvcResult result = call(post(BASE + "/invoice-audit-log"), admin, body);
        assertThat(ReformItSupport.status(result)).isIn(400, 404);
        if (ReformItSupport.status(result) == 400) {
            assertThat(it.code(result)).isEqualTo("error.auditLog.status.system");
        }
    }

    // ------------------------------------------------------------------ CT-09, CT-10: the rule changed after the correction

    @Test
    void aRuleChangedAfterTheCorrectionIsAConflictResolvedByKeepingOrUsingTheRule() throws Exception {
        String ruleId = rule("TEC-001", "1102");
        try {
            ok(put(route(note)), admin, change(1, "CFOP", "2101"));
            assertThat(ok(get(route(note)), admin).get("conflitos").asInt()).isZero();

            changeRule(ruleId, "1556", 1);
            JsonNode conflict = ok(get(route(note)), admin);
            assertThat(conflict.get("conflitos").asInt()).isEqualTo(1);
            assertThat(field(conflict, 1, "CFOP").get("conflito").get("valorRegra").asText()).isEqualTo("2556");

            // CT-09: keep the manual value - the conflict goes away, the value stays, the trail says so
            JsonNode kept = ok(post(route(note) + "/conflitos"), admin, decision(1L, "MANTER_MANUAL"));
            assertThat(kept.get("versao").asLong()).isEqualTo(2);
            assertThat(kept.get("conflitos").asInt()).isZero();
            assertThat(field(kept, 1, "CFOP").get("efetivo").asText()).isEqualTo("2101");
            assertThat(field(kept, 1, "CFOP").get("origem").asText()).isEqualTo("MANUAL");
            assertThat(ok(get(route(note) + "/historico"), admin).get("content").get(0).get("acao").asText()).isEqualTo("CONFLITO_MANTIDO");

            // CT-10: the rule changes again - this time the rule is used: the manual field is undone and the rule applies
            changeRule(ruleId, "1557", 2);
            JsonNode used = ok(post(route(note) + "/conflitos"), admin, decision(2L, "USAR_REGRA"));
            assertThat(used.get("versao").asLong()).isEqualTo(3);
            assertThat(field(used, 1, "CFOP").get("origem").asText()).isEqualTo("REGRA");
            assertThat(field(used, 1, "CFOP").get("efetivo").asText()).isEqualTo("2557");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_fields WHERE document_id = ? AND deleted = 0",
                    Integer.class, note)).isZero();
            assertThat(Files.readString(Path.of(jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?",
                    String.class, note)))).contains("<CFOP>2557</CFOP>").doesNotContain("(manual)");
            // a decision where there is no conflict is refused
            assertThat(ReformItSupport.status(call(post(route(note) + "/conflitos"), admin, decision(3L, "USAR_REGRA")))).isEqualTo(409);
        } finally {
            jdbc.update("DELETE FROM product_fiscal_rules WHERE id = ?", ruleId);
        }
    }

    // ------------------------------------------------------------------ undo with nothing to undo

    @Test
    void undoWithoutAnyActiveFieldIsRefusedWithoutAnEmptyEventOrANewVersion() throws Exception {
        MvcResult result = call(post(route(note) + "/desfazer"), admin, "{\"versao\":0,\"motivo\":\"" + REASON + "\"}");

        assertThat(ReformItSupport.status(result)).isEqualTo(400);
        assertThat(it.code(result)).isEqualTo("error.fiscalXml.manualRectification.nothing.to.undo");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_events WHERE document_id = ?", Integer.class, note)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rects WHERE document_id = ?", Integer.class, note)).isZero();
    }

    // ------------------------------------------------------------------ CT-13 to CT-15: apply to the product rule

    @Test
    void applyingToTheRuleCreatesTheSuppliersRuleThenChangesOnlyTheCorrectedFields() throws Exception {
        // CT-13: no rule yet - the CFOP corrected now creates it, for this supplier
        JsonNode created = ok(put(route(note)), admin, """
                {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":1,"campo":"CFOP","valor":"2101"}],"aplicarNaRegra":[1]}""".formatted(REASON));
        assertThat(created.get("itens").get(0).get("regraId").isNull()).isFalse();
        assertThat(jdbc.queryForObject("SELECT cfop_correto FROM product_fiscal_rules WHERE company_id = ? AND codigo_produto = 'TEC-001'"
                + " AND documento_fornecedor = ?", String.class, company, SUPPLIER)).isEqualTo("2101");
        assertThat(ok(get(route(note) + "/historico"), admin).get("content").get(0).get("regraAtualizada").asBoolean()).isTrue();

        // CT-14: the rule exists - only the field corrected now changes, the CFOP of the rule stays
        ok(put(route(note)), admin, """
                {"versao":1,"motivo":"%s","alteracoes":[{"numeroItem":1,"campo":"NCM","valor":"52081100"}],"aplicarNaRegra":[1]}""".formatted(REASON));
        assertThat(jdbc.queryForMap("SELECT cfop_correto, ncm_correto FROM product_fiscal_rules WHERE company_id = ? AND codigo_produto = 'TEC-001'",
                company)).containsEntry("cfop_correto", "2101").containsEntry("ncm_correto", "52081100");

        // CT-15: a new rule needs the entry CFOP - an NCM alone is refused and nothing is saved
        MvcResult refused = call(put(route(note)), admin, """
                {"versao":2,"motivo":"%s","alteracoes":[{"numeroItem":2,"campo":"NCM","valor":"52082200"}],"aplicarNaRegra":[2]}""".formatted(REASON));
        assertThat(ReformItSupport.status(refused)).isEqualTo(400);
        assertThat(it.code(refused)).isEqualTo("error.fiscalXml.manualRectification.rule.cfop.required");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_fields WHERE document_id = ? AND item_number = 2 AND deleted = 0",
                Integer.class, note)).isZero();
        assertThat(jdbc.queryForObject("SELECT version FROM fiscal_document_manual_rects WHERE document_id = ?", Long.class, note)).isEqualTo(2L);
    }

    // ------------------------------------------------------------------ CT-16: Fronteira uses the manual CFOP

    @Test
    void theFronteiraReportUsesTheManualCfopOfTheItem() throws Exception {
        String period = YearMonth.from(NOW.minusDays(2)).toString();
        Timestamp at = Timestamp.valueOf(NOW);
        String extract = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, icms_a_recolher, imported_at, imported_by, deleted,"
                + " created_by, created_date) VALUES (?, ?, ?, '0001', 100.00, ?, 'qa', 0, 'qa', ?)", extract, company, period, at, at);
        jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, 1, 'R1', '12/12/2026', '1', 'MG', 1500.00, 100.00, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), extract, SUPPLIER, at);
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("companyId", company);
        rule.put("kind", "FORMULA");
        rule.put("descricao", "Fórmula do exemplo");
        rule.put("cnpjFornecedor", SUPPLIER);
        rule.put("formula", "valor_produto * 0.1");
        rule.put("fundamento", "Exemplo fictício");
        try {
            ok(post(FRONTEIRA + "/regras"), admin, json.writeValueAsString(rule));
            ok(put(route(note)), admin, change(1, "CFOP", "2101"));

            JsonNode report = ok(get(FRONTEIRA).param("companyId", company).param("periodo", period), admin);

            JsonNode item = null;
            for (JsonNode line : report.get("lines")) {
                if ("1".equals(line.get("numeroNota").asText())) {
                    item = line.get("calculo").get("itens").get(0);
                }
            }
            assertThat(item).as("the note in the report").isNotNull();
            assertThat(item.get("cfopEfetivo").asText()).isEqualTo("2101");
            assertThat(item.get("cfopRetificado").asBoolean()).isTrue();
            assertThat(item.get("cfopOrigem").asText()).isEqualTo("RECTIFIED");
            assertThat(item.get("cfop").asText()).as("the supplier's CFOP stays the issued one").isEqualTo("6101");
        } finally {
            jdbc.update("DELETE FROM fronteira_rules WHERE company_id = ?", company);
            jdbc.update("DELETE n FROM efisco_extract_notes n JOIN efisco_extracts e ON e.id = n.extract_id WHERE e.company_id = ?", company);
            jdbc.update("DELETE FROM efisco_extracts WHERE company_id = ?", company);
        }
    }

    // ------------------------------------------------------------------ CT-17: the Domínio export uses the manual CFOP

    @Test
    void theDominioPreviewUsesTheManualCfopAndHoldingTheIssuedValueKeepsTheSuppliersOwn() throws Exception {
        String ruleId = rule("TEC-002", "1556");
        try {
            ok(post(BASE + "/integrations/xmls/" + note + "/retificar"), admin);
            assertThat(jdbc.queryForObject("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ? AND item_number = 2",
                    String.class, note)).isEqualTo("2556");
            // item 1 corrected by hand; item 2 holds the value the supplier issued against the rule (MR-RN-07)
            ok(put(route(note)), admin, """
                    {"versao":0,"motivo":"%s","alteracoes":[{"numeroItem":1,"campo":"CFOP","valor":"2101"},
                    {"numeroItem":2,"campo":"CFOP","valor":"2102"}]}""".formatted(REASON));

            String day = NOW.minusDays(2).toLocalDate().toString();
            JsonNode preview = ok(post(BASE + "/dominio-exports/xml/preview"), admin, json.writeValueAsString(Map.of(
                    "companyId", company, "dataEmissaoInicio", day, "dataEmissaoFim", day)));

            JsonNode corrected = previewItem(preview, 1);
            assertThat(corrected.get("supplierCfop").asText()).isEqualTo("6101");
            assertThat(corrected.get("rectifiedCfop").asText()).isEqualTo("2101");
            assertThat(corrected.get("mirrorCfop").asText()).isEqualTo("6101");
            // the held item keeps the CFOP the supplier issued: it is not a CFOP change, so it has no row of its own (no mirror)
            assertThat(preview.get("items").get("content")).extracting(item -> item.get("itemNumber").asInt()).containsExactly(1);
        } finally {
            jdbc.update("DELETE FROM product_fiscal_rules WHERE id = ?", ruleId);
        }
    }

    private static JsonNode previewItem(JsonNode preview, int itemNumber) {
        for (JsonNode item : preview.get("items").get("content")) {
            if (item.get("itemNumber").asInt() == itemNumber) {
                return item;
            }
        }
        throw new AssertionError("item " + itemNumber + " not in the preview: " + preview.get("items"));
    }

    private String rule(String code, String cfop) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO product_fiscal_rules (id, company_id, codigo_produto, cfop_correto, documento_fornecedor, deleted, created_by,"
                + " created_date) VALUES (?, ?, ?, ?, ?, 0, 'it', ?)", id, company, code, cfop, SUPPLIER, Timestamp.valueOf(NOW.minusDays(5)));
        return id;
    }

    /** The rule edited later (the instant of its last change moves forward: the correction no longer saw it). */
    private void changeRule(String id, String cfop, int days) {
        jdbc.update("UPDATE product_fiscal_rules SET cfop_correto = ?, last_modified_date = ?, last_modified_by = 'it' WHERE id = ?",
                cfop, Timestamp.valueOf(NOW.plusDays(days)), id);
    }

    private static String decision(long version, String decision) {
        return "{\"versao\":%d,\"motivo\":\"%s\",\"decisoes\":[{\"numeroItem\":1,\"campo\":\"CFOP\",\"decisao\":\"%s\"}]}".formatted(version, REASON, decision);
    }

    // ------------------------------------------------------------------ helpers

    private static String route(String documentId) {
        return BASE + "/integrations/xmls/" + documentId + "/retificacao-manual";
    }

    private static String change(int item, String field, String value) {
        return "{\"versao\":0,\"motivo\":\"%s\",\"alteracoes\":[{\"numeroItem\":%d,\"campo\":\"%s\",\"valor\":\"%s\"}]}".formatted(REASON, item, field, value);
    }

    private int rejected(String token, String body) throws Exception {
        return ReformItSupport.status(call(put(route(note)), token, body));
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

    private MvcResult call(MockHttpServletRequestBuilder request, String token) throws Exception {
        return it.call(request, token);
    }

    private MvcResult call(MockHttpServletRequestBuilder request, String token, String body) throws Exception {
        return it.call(request.contentType(MediaType.APPLICATION_JSON).content(body), token);
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, String token) throws Exception {
        return it.ok(request, token);
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, String token, String body) throws Exception {
        return it.ok(request.contentType(MediaType.APPLICATION_JSON).content(body), token);
    }

    private String note(String companyId, String accessKey, String path) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " header_destination_type, total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, ?, ?, 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, '1',"
                        + " 'Fornecedor Exemplo Ltda', '" + SUPPLIER + "', 'CNPJ', 'MG', 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ',"
                        + " '2', 1500, 120, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), companyId, accessKey, path, Timestamp.valueOf(NOW.minusDays(2)));
        item(id, 1, "TEC-001", "52081200", "6101", 1000);
        item(id, 2, "TEC-002", "52082100", "2102", 500);
        return id;
    }

    private void item(String document, int number, String code, String ncm, String cfop, int total) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, total_amount,"
                        + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, ?, ?, ?, ?, ?, 0, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, code, ncm, cfop, total);
    }
}
