package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.rest.FronteiraQaHttp.Resp;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Level;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA do CFOP retificado visivel (spec 2026-12-30, CT-01 a CT-10) e do payload completo da regra editada por HTTP real: servidor em porta aleatoria, cliente
 * java.net.http, MySQL local. As contas da spec (CT-01 a CT-14) saem do relatorio {@code GET /fronteira}; a busca
 * {@code POST /fronteira/regras/itens} (CT-15 a CT-23) e conferida contra o proprio relatorio (R-01); a Entrega C (CFOP
 * efetivo da nota retificada decide o tratamento) tem notas retificadas com e sem mudanca de CFOP. Dados ficticios
 * (@exemplo.test, CNPJ ficticio valido), apagados no fim; um @AfterEach varre os logs atras de dado sensivel.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=it.qacfv.csadmin",
        "taxify.platform.firm-id=" + FronteiraCfopRetificadoQaHttpTest.PLATFORM_FIRM
})
class FronteiraCfopRetificadoQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000cf0b2";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 28, 9, 0);
    private static final String FRONTEIRA = "/fronteira";
    private static final String CNPJ_A = "11222333000181";
    private static final String PERIOD = "2026-12";

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private FronteiraQaHttp http;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final Logger fronteiraLogger = (Logger) LoggerFactory.getLogger("br.com.cshub.taxify.service.fronteira");
    private Level previousLevel;
    private final List<String> secrets = new CopyOnWriteArrayList<>();
    private final List<String> globalRules = new CopyOnWriteArrayList<>();
    private ReformItSupport it;
    private String e1;
    private String f;       // PE company with the December data
    private String g;       // PE company of the same firm, outside the fiscal user's portfolio
    private String b;       // company of another firm
    private String z;       // company of a blocked firm
    private String admin;
    private String fiscal1;
    private String management;
    private String financial;
    private String adminE2;
    private String adminZ;
    private String csadmin;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(null, json, jdbc, passwordEncoder, NOW, "qacfv");
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).as("JDBC URL").startsWith("jdbc:mysql://localhost:");
        System.out.println("QA-JDBC-URL " + url.replaceAll("\\?.*", ""));
        http = new FronteiraQaHttp(port, json);

        it.removeFirm(PLATFORM_FIRM);
        it.rawFirm(PLATFORM_FIRM, "CS Hub (teste QA)", null);
        it.user(PLATFORM_FIRM, "it.qacfv.csadmin", "ADMIN", null);

        e1 = it.firm("Escritório Exemplo", "ACTIVE");
        f = it.company(e1, "Comércio Exemplo Ltda", CNPJ_A, null);
        g = it.company(e1, "Outra Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        String e2 = it.firm("Escritório Dois", "ACTIVE");
        b = it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String zFirm = it.firm("Escritório Bloqueado", "BLOCKED");
        z = it.company(zFirm, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);

        it.user(e1, "admin", "ADMIN", null);
        String fiscal = it.user(e1, "fiscal1", "EMPLOYEE", "FISCAL");
        it.portfolio(fiscal, f);
        String mgmt = it.user(e1, "gestao", "EMPLOYEE", "MANAGEMENT");
        it.portfolio(mgmt, f);
        it.user(e1, "financeiro", "EMPLOYEE", "FINANCIAL");
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(zFirm, "admin.z", "ADMIN", null);
        for (String login : List.of("admin", "fiscal1", "gestao", "financeiro", "admin.e2", "admin.z")) {
            secrets.add(it.login(login));
        }
        secrets.addAll(List.of(CNPJ_A, "Comércio Exemplo", "Fornecedor Exemplo", "Outra Exemplo", "Empresa Dois", "Empresa Bloqueada",
                "Escritório Exemplo", "@exemplo.test", "Pessoa "));
        admin = http.token(it, "admin");
        fiscal1 = http.token(it, "fiscal1");
        management = http.token(it, "gestao");
        financial = http.token(it, "financeiro");
        adminE2 = http.token(it, "admin.e2");
        adminZ = http.token(it, "admin.z");
        csadmin = http.token(it, "it.qacfv.csadmin");
        secrets.addAll(List.of(admin, fiscal1, management, financial, adminE2, adminZ, csadmin));

        previousLevel = fronteiraLogger.getLevel();
        fronteiraLogger.setLevel(Level.DEBUG);
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() throws Exception {
        rootLogger.detachAppender(logs);
        fronteiraLogger.setLevel(previousLevel);
        try {
            List<String> leaks = new ArrayList<>();
            for (ILoggingEvent event : logs.list) {
                String text = event.getFormattedMessage() + (event.getThrowableProxy() == null ? ""
                        : " " + event.getThrowableProxy().getMessage());
                for (String secret : secrets) {
                    if (secret != null && secret.length() >= 4 && text.contains(secret)) {
                        leaks.add(event.getLoggerName() + ": " + text);
                    }
                }
                if (text.contains("Bearer ") || text.matches("(?s).*eyJ[A-Za-z0-9_-]{10,}\\..*")) {
                    leaks.add(event.getLoggerName() + ": token " + text);
                }
            }
            long searchLogs = logs.list.stream().filter(e -> e.getFormattedMessage().startsWith("fronteira rule items")).count();
            System.out.println("QA-LOG linhas 'fronteira rule items' vistas: " + searchLogs);
            assertThat(leaks).as("dado sensivel em log").isEmpty();
        } finally {
            if (it != null) {
                for (String id : globalRules) {
                    jdbc.update("DELETE FROM fronteira_rules WHERE id = ?", id);
                }
                for (String company : new String[]{f, g, b, z}) {
                    if (company != null) {
                        jdbc.update("DELETE n FROM efisco_extract_notes n JOIN efisco_extracts e ON e.id = n.extract_id WHERE e.company_id = ?", company);
                        jdbc.update("DELETE FROM efisco_extracts WHERE company_id = ?", company);
                        jdbc.update("DELETE FROM fronteira_rules WHERE company_id = ?", company);
                        jdbc.update("DELETE FROM product_fiscal_rules WHERE company_id = ?", company);
                    }
                }
                it.removeAll();
                it.removeFirm(PLATFORM_FIRM);
            }
        }
    }


    private static final String P = "2026-12";

    /** Notas A..E da spec (CT-01 a CT-05). A e D no extrato; B, C e E sem cobranca. */
    private void seed() {
        LocalDateTime day = LocalDateTime.of(2026, 12, 10, 10, 0);
        String rect = "xml/retificado.xml";
        String a = note(f, "101", day, rect, false);
        itemRow(a, 1, "85044010", "6102", "2551", "1000.00");
        itemRow(a, 2, "22220002", "6102", "6102", "1000.00");
        String b = note(f, "102", day, rect, false);
        itemRow(b, 1, "33330003", "6102", "6102", "1000.00");
        String c = note(f, "103", day, null, false);
        itemRow(c, 1, "44440004", "6102", "6102", "1000.00");
        jdbc.update("UPDATE fiscal_document_items SET product_code = 'PC-C' WHERE document_id = ?", c);
        String d = note(f, "104", day, null, false);
        itemRow(d, 1, "85044010", "6102", "6102", "1000.00");
        String e = note(f, "105", day, rect, false);
        itemRow(e, 1, "55550005", "6102", "2551", "1000.00");
        itemRow(e, 2, "55550006", "6102", "2551", "1000.00");
        itemRow(e, 3, "55550007", "6910", "2910", "1000.00");
        Timestamp at = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO product_fiscal_rules (id, company_id, codigo_produto, cfop_correto, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'PC-C', '1556', 0, 'qa', ?)", UUID.randomUUID().toString(), f, at);
        String extract = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, imported_at, imported_by, deleted, created_by,"
                + " created_date) VALUES (?, ?, '2026-12', '0001', ?, 'qa', 0, 'qa', ?)", extract, f, at, at);
        int linha = 1;
        for (String n : new String[]{"101", "104"}) {
            jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                            + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, ?, ?, '10/12/2026', ?, 'MG', 1000.00, 100.00, '11222333000181', 0, 'qa', ?)",
                    UUID.randomUUID().toString(), extract, linha, "R" + linha, n, at);
            linha++;
        }
        jdbc.update("UPDATE product_fiscal_rules SET deleted = 0 WHERE company_id = ?", f);
    }

    private JsonNode calcOf(JsonNode report, String number) {
        for (JsonNode l : report.get("lines")) {
            if (number.equals(l.get("numeroNota").asText())) {
                return l;
            }
        }
        for (JsonNode u : report.get("semCobranca")) {
            if (number.equals(u.get("numero").asText())) {
                return u;
            }
        }
        throw new AssertionError("nota " + number + " fora do relatorio");
    }

    private JsonNode noteOf(JsonNode row) {
        return row.has("nota") && !row.get("nota").isNull() ? row.get("nota") : row;
    }

    private String swaps(JsonNode note) {
        List<String> out = new ArrayList<>();
        note.get("cfopTrocas").forEach(t -> out.add(t.get("fornecedor").asText() + ">" + t.get("retificado").asText()));
        return String.join(",", out);
    }

    private java.util.Set<String> matched(String cfops) throws Exception {
        Resp r = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P + "&cfops=" + cfops, admin);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        JsonNode sel = r.body().get("cfopFilter");
        java.util.Set<String> out = new java.util.TreeSet<>();
        for (JsonNode l : r.body().get("lines")) {
            for (JsonNode m : sel.get("matchingLines")) {
                if (m.asInt() == l.get("linha").asInt()) {
                    out.add(l.get("numeroNota").asText());
                }
            }
        }
        for (JsonNode u : r.body().get("semCobranca")) {
            for (JsonNode m : sel.get("matchingUncharged")) {
                if (m.asText().equals(u.get("documentId").asText())) {
                    out.add(u.get("numero").asText());
                }
            }
        }
        return out;
    }

    @Test
    void ct01ToCt05DisplayFieldsOverTheReport() throws Exception {
        seed();
        modal();
        JsonNode report = report(P);
        // CT-01
        JsonNode a = calcOf(report, "101");
        assertThat(noteOf(a).get("cfopRetificado").asBoolean()).isTrue();
        assertThat(swaps(noteOf(a))).isEqualTo("6102>2551");
        assertThat(noteOf(a).get("cfops").toString()).isEqualTo("[\"6102\"]");
        JsonNode ai = a.get("calculo").get("itens");
        assertThat(ai.get(0).get("cfopRetificado").asBoolean()).isTrue();
        assertThat(ai.get(0).get("cfopEfetivo").asText()).isEqualTo("2551");
        assertThat(ai.get(0).get("cfopEntrada").asText()).isEqualTo("2551");
        assertThat(ai.get(0).get("cfopOrigem").asText()).isEqualTo("RECTIFIED");
        assertThat(ai.get(0).get("cfopOrigemLabel").asText()).isEqualTo("retificado");
        assertThat(ai.get(0).get("cfop").asText()).as("cfop continua o do fornecedor").isEqualTo("6102");
        assertThat(ai.get(1).get("cfopRetificado").asBoolean()).isFalse();
        assertThat(ai.get(1).get("cfopEntrada").asText()).isEqualTo("2102");
        assertThat(ai.get(1).get("cfopOrigem").asText()).isEqualTo("SUPPLIER");
        assertThat(ai.get(1).get("cfopOrigemLabel").asText()).isEqualTo("espelho do fornecedor");
        // CA-04: cfopEntrada igual ao CFOP citado na memoria
        assertThat(lines(ai.get(0).get("memoria"))).anyMatch(l -> l.contains("CFOP de entrada 2551, do CFOP efetivo da nota retificada 2551"));
        // CT-02
        JsonNode b = calcOf(report, "102");
        assertThat(noteOf(b).get("cfopRetificado").asBoolean()).isFalse();
        assertThat(noteOf(b).get("cfopTrocas")).isEmpty();
        assertThat(b.get("calculo").get("itens").get(0).get("cfopRetificado").asBoolean()).isFalse();
        // CT-03
        JsonNode ci = calcOf(report, "103").get("calculo").get("itens").get(0);
        assertThat(ci.get("cfopOrigem").asText()).isEqualTo("PRODUCT_RULE");
        assertThat(ci.get("cfopEntrada").asText()).isEqualTo("1556");
        assertThat(ci.get("cfopOrigemLabel").asText()).isEqualTo("regra do produto");
        assertThat(ci.get("cfopRetificado").asBoolean()).isFalse();
        assertThat(noteOf(calcOf(report, "103")).get("cfopRetificado").asBoolean()).isFalse();
        // CT-04
        JsonNode di = calcOf(report, "104").get("calculo").get("itens").get(0);
        assertThat(di.get("cfopOrigem").asText()).isEqualTo("SUPPLIER");
        assertThat(di.get("cfopEntrada").asText()).isEqualTo("2102");
        // CT-05
        assertThat(swaps(noteOf(calcOf(report, "105")))).isEqualTo("6102>2551,6910>2910");
        // todos os campos novos sempre presentes
        for (JsonNode row : new JsonNode[]{a, b, calcOf(report, "105")}) {
            for (JsonNode i : row.get("calculo").get("itens")) {
                for (String k : new String[]{"cfopEfetivo", "cfopEntrada", "cfopOrigem", "cfopOrigemLabel", "cfopRetificado"}) {
                    assertThat(i.has(k)).as(k).isTrue();
                }
            }
        }
    }

    @Test
    void ct07TopFilterByTheSameSetAsTheRuleAndTheSummaryDoesNotChange() throws Exception {
        seed();
        modal();
        assertThat(matched("2551")).as("so a nota retificada para 2551 (A e E)").containsExactly("101", "105");
        assertThat(matched("6102")).containsExactly("101", "102", "103", "104", "105");
        assertThat(matched("2102")).as("entrada espelho: A (item 2), B, C? nao (1556), D").containsExactly("101", "102", "104");
        assertThat(matched("1556")).containsExactly("103");
        assertThat(matched("2910")).containsExactly("105");
        // CA-08 / CT-06: resumo, guia e valores iguais com e sem filtro
        JsonNode plain = report(P);
        for (String cfops : new String[]{"2551", "6102,2102", "9999"}) {
            JsonNode cut = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P + "&cfops=" + cfops, admin).body();
            assertThat(cut.get("summary")).as("summary " + cfops).isEqualTo(plain.get("summary"));
            assertThat(cut.get("lines")).as("lines " + cfops).isEqualTo(plain.get("lines"));
            assertThat(cut.get("semCobranca")).as("semCobranca " + cfops).isEqualTo(plain.get("semCobranca"));
            assertThat(cut.get("previaIcms")).isEqualTo(plain.get("previaIcms"));
        }
        // valores exatos: 1000 x 20,5% - 70 = 135,00 por item sem encerramento (6102 -> 2102)
        assertThat(calcOf(plain, "104").get("calculo").get("itens").get(0).get("valor").decimalValue()).isEqualByComparingTo("135.00");
    }

    @Test
    void ct08SearchItemsMarksTheRectifiedCfop() throws Exception {
        seed();
        modal();
        JsonNode result = search(f, P, rule("ncm", "85044010"), null, null, admin);
        Map<String, JsonNode> chips = new LinkedHashMap<>();
        result.get("cfopsDoMes").forEach(c -> chips.put(c.get("cfop").asText(), c));
        assertThat(chips.get("2551").get("itens").asInt()).isEqualTo(1);
        assertThat(chips.get("2551").get("itensRetificados").asInt()).isEqualTo(1);
        assertThat(chips.get("2102").get("itensRetificados").asInt()).isZero();
        assertThat(chips.get("6102").get("itensRetificados").asInt()).isZero();
        JsonNode ai = findItem(result, "101/1");
        assertThat(ai.get("cfopRetificado").asBoolean()).isTrue();
        assertThat(ai.get("cfopOrigem").asText()).isEqualTo("RECTIFIED");
        assertThat(ai.get("cfopFornecedor").asText()).isEqualTo("6102");
        assertThat(ai.get("cfopEfetivo").asText()).isEqualTo("2551");
        assertThat(ai.get("cfopEntrada").asText()).isEqualTo("2551");
        JsonNode di = findItem(result, "104/1");
        assertThat(di.get("cfopRetificado").asBoolean()).isFalse();
        assertThat(di.get("cfopOrigem").asText()).isEqualTo("SUPPLIER");
        // R-01: a busca e o relatorio dizem o mesmo CFOP de entrada
        assertThat(ai.get("cfopEntrada").asText()).isEqualTo(
                calcOf(report(P), "101").get("calculo").get("itens").get(0).get("cfopEntrada").asText());
    }

    @Test
    void ct09ct10IsolationAndBlockedFirm() throws Exception {
        seed();
        modal();
        Resp other = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P, adminE2);
        assertThat(other.status()).isEqualTo(404);
        assertThat(other.raw()).doesNotContain("101", "Fornecedor Exemplo", CNPJ_A);
        Resp otherCut = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P + "&cfops=2551", adminE2);
        assertThat(otherCut.status()).isEqualTo(404);
        Resp otherSearch = http.post(searchUrl(f, P, null, null), adminE2, json.writeValueAsString(rule("ncm", "85044010")));
        assertThat(otherSearch.status()).isEqualTo(404);
        assertThat(otherSearch.raw()).doesNotContain("101");
        assertThat(http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P, null).status()).isEqualTo(401);
        // fiscal fora da carteira (g) e sem token
        assertThat(http.get(FRONTEIRA + "?companyId=" + g + "&periodo=" + P, fiscal1).status()).isEqualTo(404);
        assertThat(http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P, financial).status()).isIn(403, 404);
        // bloqueado: leitura funciona
        assertThat(http.get(FRONTEIRA + "?companyId=" + z + "&periodo=" + P, adminZ).status()).isEqualTo(200);
        assertThat(http.get(FRONTEIRA + "?companyId=" + z + "&periodo=" + P + "&cfops=2551", adminZ).status()).isEqualTo(200);
        assertThat(http.post(searchUrl(z, P, null, null), adminZ, json.writeValueAsString(rule("ncm", "85044010"))).status()).isEqualTo(200);
        // fiscal da carteira le normalmente
        assertThat(http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P + "&cfops=2551", fiscal1).status()).isEqualTo(200);
    }

    /** Bug B no backend: o PUT com todos os campos persiste todos (GET depois) e reenviar sem mexer nao perde nada. */
    @Test
    void editingARuleResendsAndPersistsEveryField() throws Exception {
        Map<String, Object> full = new LinkedHashMap<>();
        full.put("companyId", f);
        full.put("kind", "FORMULA");
        full.put("descricao", "Regra completa exemplo");
        full.put("ncm", "8504");
        full.put("cest", "2100100");
        full.put("codigoProduto", "PROD-77");
        full.put("cnpjFornecedor", "11222333000181");
        full.put("cfops", List.of("6102", "2551", "2102"));
        full.put("formula", "valor_produto * 0.1");
        full.put("aplicaEm", "USO_CONSUMO");
        full.put("fundamento", "Exemplo ficticio");
        full.put("link", "https://exemplo.test/norma");
        full.put("validFrom", "2026-01-01");
        full.put("validUntil", "2026-12-31");
        Resp created = http.post(FRONTEIRA + "/regras", admin, json.writeValueAsString(full));
        assertThat(created.status()).as(created.raw()).isEqualTo(200);
        String id = created.body().get("id").asText();

        // o front reenvia exatamente o que leu (GET) mais o CFOP pendente confirmado
        JsonNode read = ruleFromList(id);
        Map<String, Object> resend = new LinkedHashMap<>(full);
        resend.put("cfops", List.of("6102", "2551", "2102", "6910"));
        Resp put = http.put(FRONTEIRA + "/regras/" + id, admin, json.writeValueAsString(resend));
        assertThat(put.status()).as(put.raw()).isEqualTo(200);
        JsonNode after = ruleFromList(id);
        assertThat(after.get("cfops").toString()).isEqualTo("[\"2102\",\"2551\",\"6102\",\"6910\"]");
        for (String k : new String[]{"descricao", "ncm", "cest", "codigoProduto", "cnpjFornecedor", "formula", "aplicaEm", "fundamento", "link", "validFrom", "validUntil", "kind"}) {
            assertThat(after.get(k)).as("campo " + k + " preservado").isEqualTo(read.get(k));
        }
        assertThat(after.get("aplicaEm").asText()).isEqualTo("USO_CONSUMO");
        assertThat(after.get("validFrom").asText()).isEqualTo("2026-01-01");
        assertThat(after.get("validUntil").asText()).isEqualTo("2026-12-31");
        // reenviar identico (sem mexer) e idempotente
        Resp same = http.put(FRONTEIRA + "/regras/" + id, admin, json.writeValueAsString(resend));
        assertThat(same.status()).isEqualTo(200);
        assertThat(ruleFromList(id).get("cfops")).isEqualTo(after.get("cfops"));
        assertThat(count()).isEqualTo(1);
    }

    private JsonNode ruleFromList(String id) throws Exception {
        Resp r = http.get(FRONTEIRA + "/regras?companyId=" + f, admin);
        assertThat(r.status()).isEqualTo(200);
        for (JsonNode n : r.body()) {
            if (id.equals(n.get("id").asText())) {
                return n;
            }
        }
        throw new AssertionError("regra fora da lista");
    }

    private void modal() throws Exception {
        rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "descricao", "modal QA", "aliquota", 20.5, "fundamento", "teste qa"));
    }

    private void reset() throws Exception {
        jdbc.update("DELETE FROM fronteira_rules WHERE company_id = ?", f);
        for (String id : globalRules) {
            jdbc.update("DELETE FROM fronteira_rules WHERE id = ?", id);
        }
        globalRules.clear();
        modal();
    }

    private String rule(String token, Map<String, Object> fields) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(fields);
        body.put("companyId", f);
        Resp r = http.post(FRONTEIRA + "/regras", token, json.writeValueAsString(body));
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body().get("id").asText();
    }

    private void globalRule(Map<String, Object> fields) throws Exception {
        Resp r = http.post(FRONTEIRA + "/regras/geral", csadmin, json.writeValueAsString(fields));
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        globalRules.add(r.body().get("id").asText());
    }

    private Resp create(Map<String, Object> base, List<String> cfops) throws Exception {
        return http.post(FRONTEIRA + "/regras", admin, ruleBody(base, cfops));
    }

    private JsonNode createOk(Map<String, Object> base, List<String> cfops) throws Exception {
        Resp r = create(base, cfops);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body();
    }

    private String ruleBody(Map<String, Object> base, List<String> cfops) {
        Map<String, Object> body = new LinkedHashMap<>(base);
        body.put("cfops", cfops);
        return json.writeValueAsString(body);
    }

    private String cfopsInDb(String id) {
        return jdbc.queryForObject("SELECT cfops FROM fronteira_rules WHERE id = ?", String.class, id);
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_rules WHERE company_id = ?", Integer.class, f);
    }

    private JsonNode report(String period) throws Exception {
        Resp r = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + period, admin);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body();
    }

    /** "number/item" of every item of the report (lines of the extract and entries without charge) whose calculation used the rule. */
    private List<String> usedKeys(JsonNode report, String ruleId) {
        List<String> keys = new ArrayList<>();
        for (JsonNode line : report.get("lines")) {
            collect(keys, line.get("numeroNota").asText(), line.get("calculo"), ruleId);
        }
        for (JsonNode note : report.get("semCobranca")) {
            collect(keys, note.get("numero").asText(), note.get("calculo"), ruleId);
        }
        return keys;
    }

    private static void collect(List<String> keys, String number, JsonNode calc, String ruleId) {
        if (calc == null || calc.isNull()) {
            return;
        }
        for (JsonNode i : calc.get("itens")) {
            if (i.get("regras").toString().contains(ruleId)) {
                keys.add(number + "/" + i.get("numeroItem").asInt());
            }
        }
    }

    private JsonNode item(String number) throws Exception {
        for (JsonNode note : report(PERIOD).get("semCobranca")) {
            if (number.equals(note.get("numero").asText())) {
                return note.get("calculo").get("itens").get(0);
            }
        }
        throw new AssertionError("nota " + number + " fora do relatorio");
    }

    private BigDecimal value(String number) throws Exception {
        return item(number).get("valor").decimalValue();
    }

    private String treatment(String number) throws Exception {
        return item(number).get("tratamento").asText();
    }

    private static List<String> lines(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private String searchUrl(String company, String period, Integer page, Integer size) {
        return FRONTEIRA + "/regras/itens?companyId=" + company + "&periodo=" + period + (page == null ? "" : "&page=" + page)
                + (size == null ? "" : "&size=" + size);
    }

    private JsonNode search(String company, String period, Map<String, Object> rule, Integer page, Integer size, String token) throws Exception {
        Resp r = http.post(searchUrl(company, period, page, size), token, json.writeValueAsString(rule));
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body();
    }

    private static Map<String, Object> rule(Object... keyValues) {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "ALIQUOTA_INTERNA");
        for (int i = 0; i < keyValues.length; i += 2) {
            rule.put((String) keyValues[i], keyValues[i + 1]);
        }
        return rule;
    }

    private static List<String> itemKeys(JsonNode result) {
        List<String> keys = new ArrayList<>();
        result.get("itens").forEach(i -> keys.add(i.get("numero").asText() + "/" + i.get("numeroItem").asInt()));
        return keys;
    }

    private static JsonNode findItem(JsonNode result, String key) {
        for (JsonNode i : result.get("itens")) {
            if (key.equals(i.get("numero").asText() + "/" + i.get("numeroItem").asInt())) {
                return i;
            }
        }
        return null;
    }

    private void item(String company, String number, String cfop, String effective, String ncm, LocalDateTime issued, String rectified,
                      boolean canceled) {
        String doc = note(company, number, issued, rectified, canceled);
        itemRow(doc, 1, ncm, cfop, effective, "1000.00");
    }

    private String note(String company, String number, LocalDateTime issuedAt, String rectified, boolean canceled) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, rectified_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', ?, 'INBOUND', 'RECIPIENT', ?, ?, 0, ?,"
                        + " 'Fornecedor Exemplo Ltda', '11222333000181', 'CNPJ', 'MG', 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ',"
                        + " 1000, 70, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), company, rectified, canceled ? "CANCELED" : "AUTHORIZED", Timestamp.valueOf(issuedAt), number);
        return id;
    }

    private void itemRow(String document, int number, String ncm, String cfop, String effective, String amount) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                        + " goods_origin, icms_rate, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, '0', 7, 70, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, "P-" + number, ncm, cfop, effective, new BigDecimal(amount));
    }
}
