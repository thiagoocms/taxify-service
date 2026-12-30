package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Fronteira PE, "Ajustar ICMS" (spec 2026-12-30): the report with the manual adjustments, the writes (create, change, undo), the
 * trail, the isolation between firms and the two users at once (CT-01 to CT-20, with the month of section 11: notes N1, N2, N3
 * charged 550,00, 300,00 and 120,00). Fictitious data, removed at the end; only on the local MySQL.
 */
@TaxifySpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class FronteiraAdjustmentIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);
    private static final String FRONTEIRA = BASE + "/fronteira";
    private static final String ADJUSTMENTS = FRONTEIRA + "/ajustes";
    private static final String PERIOD = "2026-12";
    private static final String REASON = "Benefício fiscal: crédito presumido conforme Decreto nº 00.000/0000, art. 0º (fictício)";
    private static final String SUPPLIER = ReformItSupport.cnpj("91111111", "0001");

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
    private String otherCompany;
    private String blockedCompany;
    private String n1;
    private String n2;
    private String n3;
    private String admin;
    private String adminOtherFirm;
    private String fiscal;
    private String fiscalOutOfPortfolio;
    private String accounting;
    private String adminBlocked;
    private String formulaRule;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itaj");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        company = it.company(firm, "Comércio Exemplo Ltda", "11444777000161", null);
        String firmTwo = it.firm("Escritório Dois", "ACTIVE");
        otherCompany = it.company(firmTwo, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String blockedFirm = it.firm("Escritório Bloqueado", "BLOCKED");
        blockedCompany = it.company(blockedFirm, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);

        it.user(firm, "admin", "ADMIN", null);
        it.user(firmTwo, "admin.dois", "ADMIN", null);
        it.user(blockedFirm, "admin.bloq", "ADMIN", null);
        String fiscalUser = it.user(firm, "fiscal1", "EMPLOYEE", "FISCAL");
        it.portfolio(fiscalUser, company);
        it.user(firm, "fiscal2", "EMPLOYEE", "FISCAL");
        it.portfolio(it.user(firm, "contabil", "EMPLOYEE", "ACCOUNTING"), company);
        admin = it.token("admin");
        adminOtherFirm = it.token("admin.dois");
        adminBlocked = it.token("admin.bloq");
        fiscal = it.token("fiscal1");
        fiscalOutOfPortfolio = it.token("fiscal2");
        accounting = it.token("contabil");

        // one rule for the supplier: 10% of the product - so the calculation of each note is the number of the spec
        formulaRule = it.ok(post(FRONTEIRA + "/regras").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(formulaRuleBody("valor_produto * 0.1"))), admin).get("id").asText();

        String extract = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, icms_a_recolher, imported_at, imported_by, deleted,"
                + " created_by, created_date) VALUES (?, ?, ?, '0001', 970.00, ?, 'qa', 0, 'qa', ?)", extract, company, PERIOD,
                Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
        n1 = chargedNote(extract, 1, "901", "550.00", "MG", false, 5500);
        n2 = chargedNote(extract, 2, "902", "300.00", "MG", false, 2000, 1000);
        n3 = chargedNote(extract, 3, "903", "120.00", "MG", false, 1000);
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            jdbc.update("DELETE FROM fronteira_icms_adjustment_events WHERE company_id IN (?, ?, ?)", company, otherCompany, blockedCompany);
            jdbc.update("DELETE FROM fronteira_icms_adjustments WHERE company_id IN (?, ?, ?)", company, otherCompany, blockedCompany);
            jdbc.update("DELETE FROM fronteira_rules WHERE company_id IN (?, ?, ?)", company, otherCompany, blockedCompany);
            it.removeAll();
        }
    }

    // ================================================================== the month of the spec

    @Test
    void ct00TheCalculationOfTheMonthIsTheOneOfTheSpecBeforeAnyAdjustment() throws Exception {
        JsonNode report = report(company, admin);
        assertThat(line(report, "901").get("calculo").get("valor").decimalValue()).isEqualByComparingTo("550.00");
        assertThat(line(report, "902").get("calculo").get("valor").decimalValue()).isEqualByComparingTo("300.00");
        assertThat(line(report, "903").get("calculo").get("valor").decimalValue()).isEqualByComparingTo("100.00");
        JsonNode summary = report.get("summary");
        assertThat(summary.get("icmsDevido").decimalValue()).isEqualByComparingTo("970.00");
        assertThat(summary.get("icmsCalculado").decimalValue()).isEqualByComparingTo("950.00");
        assertThat(summary.get("cobradoAMais").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(summary.get("valorGuia").decimalValue()).isEqualByComparingTo("950.00");
        // nothing adjusted: the new fields are there, empty
        JsonNode calc = line(report, "901").get("calculo");
        assertThat(calc.get("ajustado").asBoolean()).isFalse();
        assertThat(calc.get("selo").isNull()).isTrue();
        assertThat(calc.get("ajuste").isNull()).isTrue();
        assertThat(calc.get("valorCalculado").decimalValue()).isEqualByComparingTo("550.00");
        assertThat(report.get("ajustes").get("linhas").get("notas").asInt()).isZero();
    }

    @Test
    void ct01ct02ct03ct06TheAdjustmentsChangeTheMonthAndNothingElse(CapturedOutput output) throws Exception {
        long rulesBefore = count("fronteira_rules");
        JsonNode before = report(company, admin);

        // CT-01: Fiscal zeroes N1
        JsonNode zero = ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, null));
        assertThat(zero.get("versao").asLong()).isZero();
        assertThat(zero.get("nivel").asText()).isEqualTo("NOTA");
        assertThat(zero.get("valorCalculadoNoAjuste").decimalValue()).isEqualByComparingTo("550.00");
        assertThat(zero.get("valorAjustado").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(zero.get("selo").asText()).isEqualTo("Zerado manualmente");
        assertThat(zero.get("criadoPor").asText()).isEqualTo("Pessoa admin Fictícia");
        assertThat(zero.get("criadoEm").asText()).endsWith("-03:00");
        // CT-02: item 2 of N2 to 40,00
        JsonNode item = ok(put(ADJUSTMENTS), admin, input(n2, 2, "VALOR", "40.00", "Regime especial do fornecedor (fictício)", null));
        assertThat(item.get("nivel").asText()).isEqualTo("ITEM");
        assertThat(item.get("numeroItem").asInt()).isEqualTo(2);
        assertThat(item.get("valorCalculadoNoAjuste").decimalValue()).isEqualByComparingTo("100.00");

        JsonNode after = report(company, admin);
        JsonNode l1 = line(after, "901");
        assertThat(l1.get("resultado").asText()).isEqualTo("COBROU_A_MAIS");
        assertThat(l1.get("diferenca").decimalValue()).isEqualByComparingTo("550.00");
        assertThat(l1.get("conferido").asBoolean()).isTrue();
        assertThat(l1.get("calculo").get("valor").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(l1.get("calculo").get("minimo").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(l1.get("calculo").get("selo").asText()).isEqualTo("Zerado manualmente");
        assertThat(l1.get("calculo").get("ajuste").get("id").asText()).isEqualTo(zero.get("id").asText());
        assertThat(l1.get("calculo").get("valorCalculado").decimalValue()).isEqualByComparingTo("550.00");
        // the original memory of the items stays
        assertThat(l1.get("calculo").get("itens").get(0).get("memoria"))
                .isEqualTo(line(before, "901").get("calculo").get("itens").get(0).get("memoria"));

        JsonNode l2 = line(after, "902");
        assertThat(l2.get("calculo").get("valor").decimalValue()).isEqualByComparingTo("240.00");
        assertThat(l2.get("calculo").get("minimo").decimalValue()).isEqualByComparingTo("240.00");
        assertThat(l2.get("calculo").get("selo").asText()).isEqualTo("Ajustado manualmente · 1 item");
        assertThat(l2.get("calculo").get("itensAjustados").asInt()).isEqualTo(1);
        assertThat(l2.get("calculo").get("itens").get(0).get("valor").decimalValue()).isEqualByComparingTo("200.00");
        assertThat(l2.get("calculo").get("itens").get(0).get("ajuste").isNull()).isTrue();
        assertThat(l2.get("calculo").get("itens").get(1).get("valor").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(l2.get("calculo").get("itens").get(1).get("selo").asText()).isEqualTo("Ajustado manualmente");
        assertThat(l2.get("resultado").asText()).isEqualTo("COBROU_A_MAIS");
        assertThat(l2.get("diferenca").decimalValue()).isEqualByComparingTo("60.00");

        // CT-03: the month
        JsonNode summary = after.get("summary");
        assertThat(summary.get("icmsDevido").decimalValue()).isEqualByComparingTo("970.00");
        assertThat(summary.get("icmsCalculado").decimalValue()).isEqualByComparingTo("340.00");
        assertThat(summary.get("cobradoAMais").decimalValue()).isEqualByComparingTo("630.00");
        assertThat(summary.get("valorGuia").decimalValue()).isEqualByComparingTo("340.00");
        JsonNode totals = after.get("ajustes").get("linhas");
        assertThat(totals.get("notas").asInt()).isEqualTo(2);
        assertThat(totals.get("itens").asInt()).isEqualTo(1);
        assertThat(totals.get("icmsCalculadoOriginal").decimalValue()).isEqualByComparingTo("850.00");
        assertThat(totals.get("icmsAjustado").decimalValue()).isEqualByComparingTo("240.00");
        assertThat(totals.get("diferenca").decimalValue()).isEqualByComparingTo("-610.00");
        assertThat(totals.get("calculoMudou").asInt()).isZero();
        assertThat(after.get("ajustes").get("semCobranca").get("notas").asInt()).isZero();

        // CT-06 / CA-06: no rule created, and the other note is exactly as before
        assertThat(count("fronteira_rules")).isEqualTo(rulesBefore);
        assertThat(line(after, "903")).isEqualTo(line(before, "903"));
        assertThat(line(after, "901").get("calculo").get("itens").get(0).get("regras"))
                .isEqualTo(line(before, "901").get("calculo").get("itens").get(0).get("regras"));

        // the trail, and CA-16: the logs carry ids only
        JsonNode history = ok(get(ADJUSTMENTS + "/historico").param("companyId", company).param("periodo", PERIOD).param("documentId", n1), admin);
        assertThat(history).hasSize(1);
        assertThat(history.get(0).get("acao").asText()).isEqualTo("CRIADO");
        assertThat(history.get(0).get("usuarioNome").asText()).isEqualTo("Pessoa admin Fictícia");
        assertThat(history.get(0).get("valorCalculado").decimalValue()).isEqualByComparingTo("550.00");
        assertThat(history.get(0).get("valorAjustadoAnterior").isNull()).isTrue();
        assertThat(history.get(0).get("motivo").asText()).isEqualTo(REASON);
        assertThat(output.getAll()).contains("fronteira.adjustment action=CRIADO")
                .doesNotContain(REASON).doesNotContain("Regime especial do fornecedor").doesNotContain("11444777000161");

        // the outputs, over HTTP
        String csv = text(get(FRONTEIRA + "/relatorio.csv").param("companyId", company).param("periodo", PERIOD), admin);
        assertThat(csv).contains("Cálculo original do Taxify;Ajuste manual;Motivo do ajuste;Ajustado por;Ajustado em;Cálculo mudou desde o ajuste")
                .contains(";550,00;nota;" + REASON + ";Pessoa admin Fictícia;").contains(";300,00;itens 2;Item 2: Regime especial");
        String request = text(get(FRONTEIRA + "/pedido-revisao.txt").param("companyId", company).param("periodo", PERIOD), admin);
        assertThat(request).contains("Há 2 nota(s) com ICMS ajustado manualmente").contains("Cenário/regra: Ajuste manual do ICMS")
                .contains("Fundamento: Motivo do ajuste: " + REASON).contains("Valor total contestado: R$").doesNotContain("Pessoa admin");
        assertThat(ReformItSupport.status(it.call(get(FRONTEIRA + "/relatorio.pdf").param("companyId", company).param("periodo", PERIOD), admin)))
                .isEqualTo(200);
        assertThat(ReformItSupport.status(it.call(get(FRONTEIRA + "/pedido-revisao.pdf").param("companyId", company).param("periodo", PERIOD), admin)))
                .isEqualTo(200);
    }

    @Test
    void ct07AnAdjustmentAboveTheChargeIsChargedBelow() throws Exception {
        ok(put(ADJUSTMENTS), admin, input(n3, null, "VALOR", "130.00", REASON, null));
        JsonNode report = report(company, admin);
        assertThat(line(report, "903").get("resultado").asText()).isEqualTo("COBROU_A_MENOS");
        assertThat(report.get("summary").get("cobradoAMenos").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(report.get("summary").get("cobradoAMais").decimalValue()).isEqualByComparingTo("0.00");
    }

    @Test
    void ct08UndoingBringsTheNoteBackAndTheTrailStays() throws Exception {
        JsonNode zero = ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, null));
        String id = zero.get("id").asText();

        MvcResult stale = it.call(delete(ADJUSTMENTS + "/" + id).param("companyId", company).param("versao", "7"), admin);
        assertThat(ReformItSupport.status(stale)).isEqualTo(409);
        assertThat(it.code(stale)).isEqualTo("error.fronteira.adjustment.version.conflict");
        assertThat(it.body(stale).get("versaoAtual").asLong()).isZero();

        assertThat(ReformItSupport.status(it.call(delete(ADJUSTMENTS + "/" + id).param("companyId", company).param("versao", "0"), admin)))
                .isEqualTo(204);
        JsonNode report = report(company, admin);
        assertThat(line(report, "901").get("resultado").asText()).isEqualTo("CONFERE");
        assertThat(line(report, "901").get("calculo").get("selo").isNull()).isTrue();
        assertThat(line(report, "901").get("calculo").get("valor").decimalValue()).isEqualByComparingTo("550.00");
        assertThat(report.get("summary").get("cobradoAMais").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(count("fronteira_icms_adjustments")).isZero();

        JsonNode history = ok(get(ADJUSTMENTS + "/historico").param("companyId", company).param("periodo", PERIOD).param("documentId", n1), admin);
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("acao").asText()).isEqualTo("DESFEITO");
        assertThat(history.get(0).get("valorAjustadoAnterior").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(history.get(0).get("valorAjustado").isNull()).isTrue();
        assertThat(history.get(0).get("motivo").asText()).isEqualTo(REASON);
        assertThat(history.get(1).get("acao").asText()).isEqualTo("CRIADO");

        // adjusting again is a new adjustment: new id, version 0; and undoing the old one is "not found"
        JsonNode again = ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, null));
        assertThat(again.get("id").asText()).isNotEqualTo(id);
        assertThat(again.get("versao").asLong()).isZero();
        MvcResult gone = it.call(delete(ADJUSTMENTS + "/" + id).param("companyId", company).param("versao", "0"), admin);
        assertThat(ReformItSupport.status(gone)).isEqualTo(404);
        assertThat(it.code(gone)).isEqualTo("error.fronteira.adjustment.not.found");
    }

    @Test
    void ct09ARuleThatChangesTheCalculationKeepsTheAdjustmentAndTheFiscalConfirmsIt() throws Exception {
        JsonNode zero = ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, null));
        // the accountant edits the rule: 5500 * 0.102 = 561,00
        ok(put(FRONTEIRA + "/regras/" + formulaRule), admin, json.writeValueAsString(formulaRuleBody("valor_produto * 0.102")));

        JsonNode report = report(company, admin);
        JsonNode calc = line(report, "901").get("calculo");
        assertThat(calc.get("valor").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(line(report, "901").get("resultado").asText()).isEqualTo("COBROU_A_MAIS");
        assertThat(calc.get("ajuste").get("valorCalculadoNoAjuste").decimalValue()).isEqualByComparingTo("550.00");
        assertThat(calc.get("ajuste").get("valorCalculadoAtual").decimalValue()).isEqualByComparingTo("561.00");
        assertThat(calc.get("ajuste").get("calculoMudou").asBoolean()).isTrue();
        assertThat(calc.get("calculoMudou").asBoolean()).isTrue();
        assertThat(report.get("ajustes").get("linhas").get("calculoMudou").asInt()).isEqualTo(1);
        assertThat(report.get("ajustes").get("linhas").get("icmsCalculadoOriginal").decimalValue()).isEqualByComparingTo("561.00");

        // PUT with the same value and reason and the stored version: 200, version 1, the warning is gone
        JsonNode confirmed = ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, 0L));
        assertThat(confirmed.get("versao").asLong()).isEqualTo(1);
        assertThat(confirmed.get("id").asText()).isEqualTo(zero.get("id").asText());
        assertThat(confirmed.get("valorCalculadoNoAjuste").decimalValue()).isEqualByComparingTo("561.00");
        JsonNode after = report(company, admin);
        assertThat(line(after, "901").get("calculo").get("calculoMudou").asBoolean()).isFalse();
        JsonNode history = ok(get(ADJUSTMENTS + "/historico").param("companyId", company).param("periodo", PERIOD).param("documentId", n1), admin);
        assertThat(history.get(0).get("acao").asText()).isEqualTo("ALTERADO");
        assertThat(history.get(0).get("valorAjustadoAnterior").decimalValue()).isEqualByComparingTo("0.00");
    }

    @Test
    void ct10AnExistingAdjustmentCanBeConfirmedAfterTheNoteLostItsRuleButANewOneCannot() throws Exception {
        ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, null));
        jdbc.update("DELETE FROM fronteira_rules WHERE id = ?", formulaRule);
        JsonNode report = report(company, admin);
        assertThat(line(report, "901").get("calculo").get("ajuste").get("calculoMudou").asBoolean()).isTrue();
        assertThat(line(report, "901").get("calculo").get("ajuste").get("valorCalculadoAtual").isNull()).isTrue();
        JsonNode confirmed = ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, 0L));
        assertThat(confirmed.get("versao").asLong()).isEqualTo(1);
        assertThat(confirmed.get("valorCalculadoNoAjuste").isNull()).isTrue();
        MvcResult fresh = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, null, "ZERAR", null, REASON, null)), admin);
        assertThat(ReformItSupport.status(fresh)).isEqualTo(409);
        assertThat(it.body(fresh).get("motivo").asText()).isEqualTo("SEM_REGRA");
    }

    // ================================================================== concurrency (CT-11 to CT-13)

    @Test
    void ct11TwoUsersCreatingTheSameTargetAtOnceGetOne200AndOne409() throws Exception {
        for (int round = 0; round < 3; round++) {
            String note = chargedNote(extractOf(company), 10 + round, "95" + round, "120.00", "MG", false, 1000);
            List<MvcResult> results = parallel(
                    () -> it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON)
                            .content(input(note, null, "VALOR", "130.00", REASON + " - Um", null)), admin),
                    () -> it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON)
                            .content(input(note, null, "VALOR", "50.00", REASON + " - Dois", null)), fiscal));
            List<Integer> statuses = results.stream().map(ReformItSupport::status).sorted().toList();
            assertThat(statuses).as("round " + round).containsExactly(200, 409);
            MvcResult loser = results.stream().filter(result -> ReformItSupport.status(result) == 409).findFirst().orElseThrow();
            assertThat(it.code(loser)).isEqualTo("error.fronteira.adjustment.version.conflict");
            assertThat(it.body(loser).get("versaoAtual").asLong()).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments WHERE document_id = ?", Integer.class, note)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustment_events WHERE document_id = ?", Integer.class, note)).isEqualTo(1);
        }
    }

    @Test
    void ct12EditingAndUndoingWithAStaleVersionIs409WithTheCurrentOne() throws Exception {
        JsonNode created = ok(put(ADJUSTMENTS), admin, input(n3, null, "VALOR", "130.00", REASON, null));
        String id = created.get("id").asText();
        // both started from version 0; the first edits (-> 1), the second still sends 0
        JsonNode first = ok(put(ADJUSTMENTS), admin, input(n3, null, "VALOR", "140.00", REASON, 0L));
        assertThat(first.get("versao").asLong()).isEqualTo(1);
        MvcResult second = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, null, "VALOR", "150.00", REASON, 0L)), fiscal);
        assertThat(ReformItSupport.status(second)).isEqualTo(409);
        assertThat(it.body(second).get("versaoAtual").asLong()).isEqualTo(1);
        // creating again while it is active
        MvcResult dup = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, null, "VALOR", "150.00", REASON, null)), fiscal);
        assertThat(ReformItSupport.status(dup)).isEqualTo(409);
        assertThat(it.body(dup).get("versaoAtual").asLong()).isEqualTo(1);
        // the first undoes with 1; the second edits with 1 and finds it gone
        assertThat(ReformItSupport.status(it.call(delete(ADJUSTMENTS + "/" + id).param("companyId", company).param("versao", "1"), admin))).isEqualTo(204);
        MvcResult gone = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, null, "VALOR", "150.00", REASON, 1L)), fiscal);
        assertThat(ReformItSupport.status(gone)).isEqualTo(409);
        assertThat(it.code(gone)).isEqualTo("error.fronteira.adjustment.version.conflict");
        assertThat(it.body(gone).has("versaoAtual")).isTrue();
        assertThat(it.body(gone).get("versaoAtual").isNull()).isTrue();
    }

    @Test
    void ct12ConcurrentEditsWithTheSameVersionLetOnlyOneThrough() throws Exception {
        ok(put(ADJUSTMENTS), admin, input(n3, null, "VALOR", "130.00", REASON, null));
        List<MvcResult> results = parallel(
                () -> it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, null, "VALOR", "140.00", REASON, 0L)), admin),
                () -> it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, null, "VALOR", "150.00", REASON, 0L)), fiscal));
        assertThat(results.stream().map(ReformItSupport::status).sorted().toList()).containsExactly(200, 409);
        assertThat(jdbc.queryForObject("SELECT version FROM fronteira_icms_adjustments WHERE document_id = ?", Long.class, n3)).isEqualTo(1L);
    }

    @Test
    void ct13TheNoteAndAnItemOfTheSameNoteNeverBothGetAdjusted() throws Exception {
        for (int round = 0; round < 3; round++) {
            String note = chargedNote(extractOf(company), 20 + round, "96" + round, "300.00", "MG", false, 2000, 1000);
            List<MvcResult> results = parallel(
                    () -> it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(note, null, "ZERAR", null, REASON, null)), admin),
                    () -> it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(note, 1, "VALOR", "50.00", REASON, null)), fiscal));
            assertThat(results.stream().map(ReformItSupport::status).sorted().toList()).as("round " + round).containsExactly(200, 409);
            MvcResult loser = results.stream().filter(result -> ReformItSupport.status(result) == 409).findFirst().orElseThrow();
            assertThat(it.code(loser)).isEqualTo("error.fronteira.adjustment.level.conflict");
            assertThat(it.body(loser).get("nivelExistente").asText()).isIn("NOTA", "ITEM");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments WHERE document_id = ?", Integer.class, note)).isEqualTo(1);
        }
    }

    @Test
    void ct05OneLevelPerNoteButDifferentItemsCanEachHaveTheirOwn() throws Exception {
        ok(put(ADJUSTMENTS), admin, input(n2, 1, "VALOR", "150.00", REASON, null));
        ok(put(ADJUSTMENTS), admin, input(n2, 2, "ZERAR", null, REASON, null));
        MvcResult note = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n2, null, "ZERAR", null, REASON, null)), admin);
        assertThat(ReformItSupport.status(note)).isEqualTo(409);
        assertThat(it.code(note)).isEqualTo("error.fronteira.adjustment.level.conflict");
        assertThat(it.body(note).get("nivelExistente").asText()).isEqualTo("ITEM");
        JsonNode calc = line(report(company, admin), "902").get("calculo");
        assertThat(calc.get("valor").decimalValue()).isEqualByComparingTo("150.00");
        assertThat(calc.get("itensAjustados").asInt()).isEqualTo(2);
        assertThat(calc.get("selo").asText()).isEqualTo("Ajustado manualmente · 2 itens");

        ok(put(ADJUSTMENTS), admin, input(n3, null, "VALOR", "130.00", REASON, null));
        MvcResult item = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, 1, "ZERAR", null, REASON, null)), admin);
        assertThat(ReformItSupport.status(item)).isEqualTo(409);
        assertThat(it.body(item).get("nivelExistente").asText()).isEqualTo("NOTA");
    }

    // ================================================================== validations, isolation, permission, blocked firm

    @Test
    void ct14TheValidationsAnswerWithTheirCodesAndWriteNothing() throws Exception {
        assertError(input(n1, null, "VALOR", "-1.00", REASON, null), 400, "error.fronteira.adjustment.value.invalid");
        assertError(input(n1, null, "VALOR", "10.005", REASON, null), 400, "error.fronteira.adjustment.value.invalid");
        assertError(input(n1, null, "VALOR", null, REASON, null), 400, "error.fronteira.adjustment.value.invalid");
        assertError(input(n1, null, "ZERAR", "5.00", REASON, null), 400, "error.fronteira.adjustment.value.invalid");
        assertError(input(n1, null, "ZERAR", null, "   curto  ", null), 400, "error.fronteira.adjustment.reason.required");
        assertError(input(n1, null, "ZERAR", null, null, null), 400, "error.fronteira.adjustment.reason.required");
        assertError(input(n1, null, "ZERAR", null, "x".repeat(501), null), 400, "error.fronteira.adjustment.reason.required");
        assertError(input(n1, null, "VALOR", "550.00", REASON, null), 400, "error.fronteira.adjustment.same.value");
        assertError(input(n1, null, "VALOR", "550.0", REASON, null), 400, "error.fronteira.adjustment.same.value");
        assertError(input(n2, 9, "VALOR", "1.00", REASON, null), 404, "error.fronteira.adjustment.item.not.found");
        assertError(input(n2, 0, "VALOR", "1.00", REASON, null), 404, "error.fronteira.adjustment.item.not.found");
        assertError(input(UUID.randomUUID().toString(), null, "ZERAR", null, REASON, null), 404, "error.fronteira.adjustment.note.not.found");
        assertError(input("não-é-uuid", null, "ZERAR", null, REASON, null), 400, "error.generic.bad.request");
        // a note of another month is not in the report of this one
        String november = note(company, "950", LocalDateTime.of(2026, 11, 10, 10, 0), "MG", false);
        assertError(input(november, null, "ZERAR", null, REASON, null), 404, "error.fronteira.adjustment.note.not.found");
        assertThat(count("fronteira_icms_adjustments")).isZero();
        assertThat(count("fronteira_icms_adjustment_events")).isZero();
    }

    @Test
    void ct14ACanceledNoteOneWithoutItemsOrWithoutARuleCannotBeAdjusted() throws Exception {
        String extract = extractOf(company);
        String canceled = chargedNote(extract, 30, "970", "50.00", "MG", true, 1000);
        assertNotAllowed(canceled, null, "NOTA_CANCELADA");
        // without items: nothing to calculate yet
        String bare = chargedNote(extract, 31, "971", "50.00", "MG", false);
        assertNotAllowed(bare, null, "SEM_CALCULO");
        // an item no rule reaches: another supplier, an NCM no table rule names
        String other = chargedNote(extract, 32, "972", "50.00", "MG", false, ReformItSupport.cnpj("92222222", "0001"), "99999999", 1000);
        assertThat(line(report(company, admin), "972").get("resultado").asText()).isEqualTo("SEM_REGRA");
        assertNotAllowed(other, null, "SEM_REGRA");
        assertNotAllowed(other, 1, "SEM_REGRA");
        assertThat(count("fronteira_icms_adjustments")).isZero();
    }

    @Test
    void ct15AnotherFirmAndAFiscalOutOfThePortfolioGetNotFoundAndNoData() throws Exception {
        JsonNode mine = ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, null));
        String id = mine.get("id").asText();
        // PUT of firm Two on the company of firm One
        MvcResult put = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, null, "ZERAR", null, REASON, null)), adminOtherFirm);
        assertThat(ReformItSupport.status(put)).isEqualTo(404);
        assertThat(put.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("901");
        // DELETE with the id of an adjustment of firm One and the company of firm Two: not found, not "it exists"
        MvcResult delete = it.call(delete(ADJUSTMENTS + "/" + id).param("companyId", otherCompany).param("versao", "0"), adminOtherFirm);
        assertThat(ReformItSupport.status(delete)).isEqualTo(404);
        assertThat(it.code(delete)).isEqualTo("error.fronteira.adjustment.not.found");
        // DELETE with the company of firm One by firm Two
        assertThat(ReformItSupport.status(it.call(delete(ADJUSTMENTS + "/" + id).param("companyId", company).param("versao", "0"), adminOtherFirm)))
                .isEqualTo(404);
        // the history
        assertThat(ReformItSupport.status(it.call(get(ADJUSTMENTS + "/historico").param("companyId", company).param("periodo", PERIOD)
                .param("documentId", n1), adminOtherFirm))).isEqualTo(404);
        // a FISCAL without the company in the portfolio
        assertThat(ReformItSupport.status(it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON)
                .content(input(n3, null, "ZERAR", null, REASON, null)), fiscalOutOfPortfolio))).isEqualTo(404);
        assertThat(ReformItSupport.status(it.call(delete(ADJUSTMENTS + "/" + id).param("companyId", company).param("versao", "0"),
                fiscalOutOfPortfolio))).isEqualTo(404);
        assertThat(ReformItSupport.status(it.call(get(ADJUSTMENTS + "/historico").param("companyId", company).param("periodo", PERIOD)
                .param("documentId", n1), fiscalOutOfPortfolio))).isEqualTo(404);
        // the adjustment of firm One is untouched; a FISCAL of the portfolio does adjust
        assertThat(count("fronteira_icms_adjustments")).isEqualTo(1);
        assertThat(ReformItSupport.status(it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON)
                .content(input(n3, null, "VALOR", "130.00", REASON, null)), fiscal))).isEqualTo(200);
        assertThat(line(report(company, fiscal), "903").get("calculo").get("ajuste").get("criadoPor").asText()).isEqualTo("Pessoa fiscal1 Fictícia");
    }

    @Test
    void ct16WhoOnlyViewsSeesTheSealsButCannotWrite() throws Exception {
        JsonNode mine = ok(put(ADJUSTMENTS), admin, input(n1, null, "ZERAR", null, REASON, null));
        MvcResult put = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(input(n3, null, "ZERAR", null, REASON, null)), accounting);
        assertThat(ReformItSupport.status(put)).isEqualTo(403);
        assertThat(ReformItSupport.status(it.call(delete(ADJUSTMENTS + "/" + mine.get("id").asText()).param("companyId", company)
                .param("versao", "0"), accounting))).isEqualTo(403);
        assertThat(line(report(company, accounting), "901").get("calculo").get("selo").asText()).isEqualTo("Zerado manualmente");
        assertThat(ok(get(ADJUSTMENTS + "/historico").param("companyId", company).param("periodo", PERIOD).param("documentId", n1), accounting))
                .hasSize(1);
        assertThat(count("fronteira_icms_adjustments")).isEqualTo(1);
    }

    @Test
    void ct17ABlockedFirmReadsEverythingAndWritesNothing() throws Exception {
        // the firm was blocked after the work: the adjustment is already there
        String extract = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, icms_a_recolher, imported_at, imported_by, deleted,"
                + " created_by, created_date) VALUES (?, ?, ?, '0001', 100.00, ?, 'qa', 0, 'qa', ?)", extract, blockedCompany, PERIOD,
                Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
        jdbc.update("INSERT INTO fronteira_rules (id, company_id, kind, descricao, cnpj_fornecedor, formula, fundamento, enabled, deleted,"
                + " created_by, created_date) VALUES (?, ?, 'FORMULA', 'Fórmula do exemplo', ?, 'valor_produto * 0.1', 'Exemplo', 1, 0, 'qa', ?)",
                UUID.randomUUID().toString(), blockedCompany, SUPPLIER, Timestamp.valueOf(NOW));
        String blockedNote = chargedNoteOf(blockedCompany, extract, 1, "801", "100.00", "MG", false, SUPPLIER, "61091000", 1000);
        String adjustmentId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fronteira_icms_adjustments (id, company_id, period, document_id, item_number, mode, adjusted_value,"
                + " calculated_value, reason, version, created_by_name, modified_by_name, deleted, created_by, created_date)"
                + " VALUES (?, ?, ?, ?, 0, 'ZERAR', 0.00, 100.00, ?, 0, 'Fiscal Um', 'Fiscal Um', 0, 'qa', ?)",
                adjustmentId, blockedCompany, PERIOD, blockedNote, REASON, Timestamp.valueOf(NOW));

        MvcResult put = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON)
                .content(input(blockedCompany, blockedNote, null, "VALOR", "50.00", REASON, 0L)), adminBlocked);
        assertThat(ReformItSupport.status(put)).isEqualTo(403);
        assertThat(it.code(put)).isEqualTo("error.firm.access.blocked");
        MvcResult delete = it.call(delete(ADJUSTMENTS + "/" + adjustmentId).param("companyId", blockedCompany).param("versao", "0"), adminBlocked);
        assertThat(ReformItSupport.status(delete)).isEqualTo(403);
        assertThat(it.code(delete)).isEqualTo("error.firm.access.blocked");

        JsonNode report = report(blockedCompany, adminBlocked);
        assertThat(line(report, "801").get("calculo").get("selo").asText()).isEqualTo("Zerado manualmente");
        assertThat(ok(get(ADJUSTMENTS + "/historico").param("companyId", blockedCompany).param("periodo", PERIOD)
                .param("documentId", blockedNote), adminBlocked)).isEmpty();
        for (String path : List.of("/relatorio.pdf", "/relatorio.csv", "/pedido-revisao.txt", "/pedido-revisao.pdf")) {
            assertThat(ReformItSupport.status(it.call(get(FRONTEIRA + path).param("companyId", blockedCompany).param("periodo", PERIOD), adminBlocked)))
                    .as(path).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments WHERE company_id = ?", Integer.class, blockedCompany)).isEqualTo(1);
    }

    // ================================================================== entries without a charge, inert adjustments, no adjustment at all

    @Test
    void ct19AnEntryWithoutAChargeCanBeAdjustedAndTheMonthPreviewDrops() throws Exception {
        String entry = note(company, "980", LocalDateTime.of(2026, 12, 15, 10, 0), "MG", false);
        item(entry, 1, "61091000", 800);
        JsonNode before = report(company, admin);
        assertThat(before.get("previaIcms").decimalValue()).isEqualByComparingTo("80.00");

        ok(put(ADJUSTMENTS), admin, input(entry, 1, "ZERAR", null, REASON, null));
        JsonNode after = report(company, admin);
        assertThat(after.get("previaIcms").decimalValue()).isEqualByComparingTo("0.00");
        JsonNode uncharged = after.get("semCobranca").get(0).get("calculo");
        assertThat(uncharged.get("selo").asText()).isEqualTo("Ajustado manualmente · 1 item");
        assertThat(uncharged.get("itens").get(0).get("selo").asText()).isEqualTo("Zerado manualmente");
        JsonNode totals = after.get("ajustes").get("semCobranca");
        assertThat(totals.get("notas").asInt()).isEqualTo(1);
        assertThat(totals.get("icmsCalculadoOriginal").decimalValue()).isEqualByComparingTo("80.00");
        assertThat(totals.get("icmsAjustado").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(after.get("ajustes").get("linhas").get("notas").asInt()).isZero();
    }

    @Test
    void ct20AnAdjustmentOfANoteThatLeftTheReportIsKeptAndComesBack() throws Exception {
        ok(put(ADJUSTMENTS), admin, input(n3, null, "VALOR", "130.00", REASON, null));
        jdbc.update("UPDATE fiscal_documents SET status = 'CANCELED' WHERE id = ?", n3);
        JsonNode canceled = report(company, admin);
        assertThat(canceled.get("ajustes").get("linhas").get("notas").asInt()).isZero();
        assertThat(line(canceled, "903").get("calculo").isNull()).isTrue();
        assertThat(count("fronteira_icms_adjustments")).isEqualTo(1);

        jdbc.update("UPDATE fiscal_documents SET status = 'AUTHORIZED' WHERE id = ?", n3);
        JsonNode back = report(company, admin);
        assertThat(back.get("ajustes").get("linhas").get("notas").asInt()).isEqualTo(1);
        assertThat(line(back, "903").get("resultado").asText()).isEqualTo("COBROU_A_MENOS");
    }

    @Test
    void ct21AMonthWithoutAnyAdjustmentHasAnEmptySummaryAndTheCsvColumnsEmpty() throws Exception {
        JsonNode report = report(company, admin);
        for (String group : List.of("linhas", "semCobranca")) {
            JsonNode totals = report.get("ajustes").get(group);
            assertThat(totals.get("notas").asInt()).isZero();
            assertThat(totals.get("itens").asInt()).isZero();
            assertThat(totals.get("icmsAjustado").decimalValue()).isEqualByComparingTo("0.00");
            assertThat(totals.get("calculoMudou").asInt()).isZero();
        }
        String csv = text(get(FRONTEIRA + "/relatorio.csv").param("companyId", company).param("periodo", PERIOD), admin);
        csv.lines().skip(1).forEach(row -> assertThat(row).endsWith(";;;;;;"));
        assertThat(text(get(FRONTEIRA + "/pedido-revisao.txt").param("companyId", company).param("periodo", PERIOD), admin))
                .doesNotContainIgnoringCase("ajustado manualmente").doesNotContain("[AJUSTE MANUAL]");
    }

    // ================================================================== helpers

    private Map<String, Object> formulaRuleBody(String formula) {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("companyId", company);
        rule.put("kind", "FORMULA");
        rule.put("descricao", "Fórmula do exemplo");
        rule.put("cnpjFornecedor", SUPPLIER);
        rule.put("formula", formula);
        rule.put("fundamento", "Exemplo fictício");
        return rule;
    }

    private JsonNode report(String companyId, String token) throws Exception {
        return ok(get(FRONTEIRA).param("companyId", companyId).param("periodo", PERIOD), token);
    }

    private static JsonNode line(JsonNode report, String number) {
        for (JsonNode line : report.get("lines")) {
            if (number.equals(line.get("numeroNota").asText())) {
                return line;
            }
        }
        for (JsonNode entry : report.get("semCobranca")) {
            if (number.equals(entry.get("numero").asText())) {
                return entry;
            }
        }
        throw new AssertionError("note " + number + " is not in the report");
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, String token, String body) throws Exception {
        return it.ok(request.contentType(MediaType.APPLICATION_JSON).content(body), token);
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, String token) throws Exception {
        return it.ok(request, token);
    }

    private String text(MockHttpServletRequestBuilder request, String token) throws Exception {
        MvcResult result = it.call(request, token);
        assertThat(ReformItSupport.status(result)).as(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private String input(String document, Integer item, String mode, String value, String reason, Long version) throws Exception {
        return input(company, document, item, mode, value, reason, version);
    }

    private String input(String companyId, String document, Integer item, String mode, String value, String reason, Long version) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("companyId", companyId);
        body.put("periodo", PERIOD);
        body.put("documentId", document);
        body.put("numeroItem", item);
        body.put("modo", mode);
        body.put("valor", value == null ? null : new BigDecimal(value));
        body.put("motivo", reason);
        body.put("versao", version);
        return json.writeValueAsString(body);
    }

    private void assertError(String body, int status, String code) throws Exception {
        MvcResult result = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON).content(body), admin);
        assertThat(ReformItSupport.status(result)).as(body + " -> " + result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(status);
        assertThat(it.code(result)).isEqualTo(code);
    }

    private void assertNotAllowed(String document, Integer item, String reason) throws Exception {
        MvcResult result = it.call(put(ADJUSTMENTS).contentType(MediaType.APPLICATION_JSON)
                .content(input(document, item, "VALOR", "1.00", REASON, null)), admin);
        assertThat(ReformItSupport.status(result)).as(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(409);
        assertThat(it.code(result)).isEqualTo("error.fronteira.adjustment.not.allowed");
        assertThat(it.body(result).get("motivo").asText()).isEqualTo(reason);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE company_id = ?", Long.class, company);
    }

    @SafeVarargs
    private List<MvcResult> parallel(Callable<MvcResult>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            CountDownLatch ready = new CountDownLatch(calls.length);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Callable<MvcResult> call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return call.call();
                }));
            }
            ready.await();
            go.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private String extractOf(String companyId) {
        return jdbc.queryForObject("SELECT id FROM efisco_extracts WHERE company_id = ? AND periodo = ?", String.class, companyId, PERIOD);
    }

    /** A note of the supplier with its items (the product values) and the line of the extract that charges it. */
    private String chargedNote(String extract, int line, String number, String charged, String uf, boolean canceled, int... products) {
        return chargedNoteOf(company, extract, line, number, charged, uf, canceled, SUPPLIER, "61091000", products);
    }

    private String chargedNote(String extract, int line, String number, String charged, String uf, boolean canceled, String supplier,
                               String ncm, int... products) {
        return chargedNoteOf(company, extract, line, number, charged, uf, canceled, supplier, ncm, products);
    }

    private String chargedNoteOf(String companyId, String extract, int line, String number, String charged, String uf, boolean canceled,
                                 String supplier, String ncm, int... products) {
        String id = note(companyId, number, LocalDateTime.of(2026, 12, 3, 10, 0).plusDays(line % 20), uf, canceled, supplier);
        int itemNumber = 0;
        for (int product : products) {
            item(id, ++itemNumber, ncm, product);
        }
        jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                        + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, ?, ?, '12/12/2026', ?, ?, ?, ?, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), extract, line, "R" + line, number, uf, new BigDecimal("1000.00"), new BigDecimal(charged),
                supplier, Timestamp.valueOf(NOW));
        return id;
    }

    private String note(String companyId, String number, LocalDateTime issuedAt, String uf, boolean canceled) {
        return note(companyId, number, issuedAt, uf, canceled, SUPPLIER);
    }

    private String note(String companyId, String number, LocalDateTime issuedAt, String uf, boolean canceled, String supplier) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', 'INBOUND', 'RECIPIENT', ?, ?, 0, ?,"
                        + " 'Fornecedor Exemplo Ltda', ?, 'CNPJ', ?, 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ',"
                        + " 1000, 70, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), companyId, canceled ? "CANCELED" : "AUTHORIZED", Timestamp.valueOf(issuedAt), number, supplier, uf);
        return id;
    }

    private void item(String document, int number, String ncm, int product) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                        + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, ?, ?, ?, '6102', '6102', ?, 0, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, "P-" + number, ncm, new BigDecimal(product));
    }
}
