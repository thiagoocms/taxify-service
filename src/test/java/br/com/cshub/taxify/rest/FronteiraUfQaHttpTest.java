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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA do filtro por UF do fornecedor na Fronteira (spec 2026-12-30-fronteira-filtro-uf, CT-01 a CT-17) por HTTP real: servidor em porta
 * aleatoria, java.net.http, MySQL local. Dados ficticios (@exemplo.test, CNPJ ficticio), apagados no fim; um @AfterEach varre os logs
 * atras de dado sensivel (login, CNPJ, nome de empresa, token) e confere que o log do recorte so traz a contagem de UFs.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class FronteiraUfQaHttpTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);
    private static final String FRONTEIRA = "/fronteira";
    private static final String CNPJ_A = "11222333000181";
    private static final String P = "2026-12";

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
    private ReformItSupport it;
    private String f;
    private String g;
    private String b;
    private String z;
    private String admin;
    private String fiscal1;
    private String adminE2;
    private String adminZ;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(null, json, jdbc, passwordEncoder, NOW, "qauf");
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).as("JDBC URL").startsWith("jdbc:mysql://localhost:");
        System.out.println("QA-JDBC-URL " + url.replaceAll("\\?.*", ""));
        http = new FronteiraQaHttp(port, json);

        String e1 = it.firm("Escritório Exemplo", "ACTIVE");
        f = it.company(e1, "Comércio Exemplo Ltda", CNPJ_A, null);
        g = it.company(e1, "Outra Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        String e2 = it.firm("Escritório Dois", "ACTIVE");
        b = it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String zFirm = it.firm("Escritório Bloqueado", "BLOCKED");
        z = it.company(zFirm, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);
        it.user(e1, "admin", "ADMIN", null);
        String fiscal = it.user(e1, "fiscal1", "EMPLOYEE", "FISCAL");
        it.portfolio(fiscal, f);
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(zFirm, "admin.z", "ADMIN", null);
        for (String login : List.of("admin", "fiscal1", "admin.e2", "admin.z")) {
            secrets.add(it.login(login));
        }
        secrets.addAll(List.of(CNPJ_A, "Comércio Exemplo", "Outra Exemplo", "Empresa Dois", "Empresa Bloqueada", "Escritório Exemplo", "@exemplo.test"));
        admin = http.token(it, "admin");
        fiscal1 = http.token(it, "fiscal1");
        adminE2 = http.token(it, "admin.e2");
        adminZ = http.token(it, "admin.z");
        secrets.addAll(List.of(admin, fiscal1, adminE2, adminZ));

        previousLevel = fronteiraLogger.getLevel();
        fronteiraLogger.setLevel(Level.DEBUG);
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(logs);
        fronteiraLogger.setLevel(previousLevel);
        try {
            List<String> leaks = new ArrayList<>();
            long cuts = 0;
            for (ILoggingEvent event : logs.list) {
                String text = event.getFormattedMessage() + (event.getThrowableProxy() == null ? "" : " " + event.getThrowableProxy().getMessage());
                for (String secret : secrets) {
                    if (secret != null && secret.length() >= 4 && text.contains(secret)) {
                        leaks.add(event.getLoggerName() + ": " + text);
                    }
                }
                if (text.contains("Bearer ") || text.matches("(?s).*eyJ[A-Za-z0-9_-]{10,}\\..*")) {
                    leaks.add(event.getLoggerName() + ": token " + text);
                }
                if (text.startsWith("fronteira cfop cut")) {
                    cuts++;
                    System.out.println("QA-LOG " + text);
                    assertThat(text).as("FR-UF-14: so contagem, nunca a sigla").doesNotContainPattern("\\b(MG|RN|BA|SP)\\b");
                }
            }
            System.out.println("QA-LOG 'fronteira cfop cut' vistos: " + cuts);
            assertThat(leaks).as("dado sensivel em log").isEmpty();
        } finally {
            for (String company : new String[]{f, g, b, z}) {
                if (company != null) {
                    jdbc.update("DELETE n FROM efisco_extract_notes n JOIN efisco_extracts e ON e.id = n.extract_id WHERE e.company_id = ?", company);
                    jdbc.update("DELETE FROM efisco_extracts WHERE company_id = ?", company);
                    jdbc.update("DELETE FROM fronteira_rules WHERE company_id = ?", company);
                }
            }
            it.removeAll();
        }
    }

    // ---- seed ------------------------------------------------------------------------------------------------------

    /** Entradas sem cobranca de dezembro: 201 MG (credito 70), 202 BA (120), 203 RN (120), 204 sem UF (70). Item 1.000,00 NCM 85044010 CFOP 6102. */
    private void seedUncharged() {
        LocalDateTime day = LocalDateTime.of(2026, 12, 10, 10, 0);
        itemRow(note(f, "201", day, "MG"), 1, "85044010", "6102", "70");
        itemRow(note(f, "202", day, "BA"), 1, "85044010", "6102", "120");
        itemRow(note(f, "203", day, "RN"), 1, "85044010", "6102", "120");
    }

    private void modal() throws Exception {
        rule(Map.of("kind", "ALIQUOTA_INTERNA", "descricao", "modal QA", "aliquota", 20.5, "fundamento", "teste qa"));
    }

    private String rule(Map<String, Object> fields) throws Exception {
        Resp r = http.post(FRONTEIRA + "/regras", admin, body(fields));
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body().get("id").asText();
    }

    private String body(Map<String, Object> fields) {
        Map<String, Object> body = new LinkedHashMap<>(fields);
        body.put("companyId", f);
        return json.writeValueAsString(body);
    }

    private static Map<String, Object> aliq(double rate, String ncm, List<String> ufs, List<String> cfops) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", "ALIQUOTA_INTERNA");
        m.put("aliquota", rate);
        m.put("fundamento", "teste qa");
        if (ncm != null) {
            m.put("ncm", ncm);
        }
        if (ufs != null) {
            m.put("ufs", ufs);
        }
        if (cfops != null) {
            m.put("cfops", cfops);
        }
        return m;
    }

    private JsonNode report(String query) throws Exception {
        Resp r = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P + (query == null ? "" : "&" + query), admin);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body();
    }

    private JsonNode uncharged(JsonNode report, String number) {
        for (JsonNode u : report.get("semCobranca")) {
            if (number.equals(u.get("numero").asText())) {
                return u;
            }
        }
        throw new AssertionError("nota " + number + " fora do relatorio");
    }

    private BigDecimal value(String number) throws Exception {
        return uncharged(report(null), number).get("calculo").get("itens").get(0).get("valor").decimalValue();
    }

    private List<String> memory(String number) throws Exception {
        List<String> out = new ArrayList<>();
        uncharged(report(null), number).get("calculo").get("itens").get(0).get("memoria").forEach(n -> out.add(n.asText()));
        return out;
    }

    // ---- CT-01 a CT-07 ----------------------------------------------------------------------------------------------

    @Test
    void ct01ct02ct03RuleWithoutUfIsTheSameAndRuleWithUfDoesNotTakeAnotherUf() throws Exception {
        seedUncharged();
        modal();
        assertThat(value("201")).isEqualByComparingTo("135.00");
        assertThat(value("202")).isEqualByComparingTo("85.00");
        assertThat(memory("201")).noneMatch(l -> l.contains("Regra por UF"));
        String a = rule(aliq(18, "8504", List.of("MG"), null));
        assertThat(value("201")).isEqualByComparingTo("110.00");
        assertThat(memory("201")).anyMatch(l -> l.equals("Regra por UF: o fornecedor é de MG; a regra vale para MG"));
        assertThat(value("202")).as("BA: A nao casa").isEqualByComparingTo("85.00");
        assertThat(value("203")).as("RN: A nao casa").isEqualByComparingTo("85.00");
        assertThat(memory("202")).noneMatch(l -> l.contains("Regra por UF"));
        // CT-07: nota sem UF do emitente (so aparece como linha do extrato; a lista sem cobranca so tem UF preenchida)
        itemRow(note(f, "204", LocalDateTime.of(2026, 12, 10, 10, 0), null), 1, "85044010", "6102", "70");
        Timestamp at = Timestamp.valueOf(NOW);
        String extract = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, imported_at, imported_by, deleted, created_by,"
                + " created_date) VALUES (?, ?, '2026-12', '0001', ?, 'qa', 0, 'qa', ?)", extract, f, at, at);
        jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                        + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, 1, 'R1', '10/12/2026', '204', 'MG', 1000.00, 100.00, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), extract, CNPJ_A, at);
        JsonNode line = report(null).get("lines").get(0);
        assertThat(line.get("nota").get("emitenteUf").isNull()).as("emitenteUf nulo quando o XML nao tem UF").isTrue();
        assertThat(line.get("calculo").get("itens").get(0).get("valor").decimalValue()).as("CT-07: sem UF nao casa").isEqualByComparingTo("135.00");
        JsonNode mgCut = report("ufs=MG").get("cfopFilter");
        assertThat(mgCut.get("matchingLines")).as("FR-UF-02: nota sem UF no XML nao casa o filtro (UF do extrato so vale sem XML)").isEmpty();
        assertThat(ruleFromList(a).get("ufs").toString()).isEqualTo("[\"MG\"]");
    }

    @Test
    void ct04ct05ct06SpecificityPlusThree() throws Exception {
        seedUncharged();
        modal();
        String x = rule(aliq(19, "8504", null, null));
        assertThat(value("201")).isEqualByComparingTo("120.00");
        rule(aliq(18, "8504", List.of("MG"), null));
        assertThat(value("201")).as("CT-04 MG: vence A").isEqualByComparingTo("110.00");
        assertThat(value("202")).as("CT-04 BA: vence X").isEqualByComparingTo("70.00");
        rule(aliq(17, null, List.of("MG"), null));
        jdbc.update("DELETE FROM fronteira_rules WHERE company_id = ? AND ncm = '8504' AND ufs IS NOT NULL", f);
        assertThat(value("201")).as("CT-05: X (NCM) vence Z (so UF)").isEqualByComparingTo("120.00");
        jdbc.update("DELETE FROM fronteira_rules WHERE id = ?", x);
        assertThat(value("201")).as("so Z: 1.000 x 17% - 70").isEqualByComparingTo("100.00");
        rule(aliq(19, "8504", null, null));
        rule(aliq(18, "8504", List.of("MG"), null));
        rule(aliq(16, "8504", null, List.of("2102")));
        assertThat(value("201")).as("CT-06").isEqualByComparingTo("90.00");
        assertThat(value("202")).as("CT-06 BA: C tambem casa (CFOP 2102): 160 - 120").isEqualByComparingTo("40.00");
    }

    // ---- CT-08, CT-13 -------------------------------------------------------------------------------------------------

    @Test
    void ct08ct13Validation() throws Exception {
        Resp ok = http.post(FRONTEIRA + "/regras", admin, body(aliq(18, "8504", List.of("mg", "MG", " rn "), null)));
        assertThat(ok.status()).as(ok.raw()).isEqualTo(200);
        String id = ok.body().get("id").asText();
        assertThat(jdbc.queryForObject("SELECT ufs FROM fronteira_rules WHERE id = ?", String.class, id)).isEqualTo("MG,RN");
        Resp bad = http.post(FRONTEIRA + "/regras", admin, body(aliq(18, "8504", List.of("XX"), null)));
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.code()).isEqualTo("error.fronteira.rule.invalid");
        assertThat(bad.message()).contains("UF XX inválida");
        assertThat(http.post(FRONTEIRA + "/regras", admin, body(aliq(18, "8505", List.of("EX"), null))).status()).as("EX invalido").isEqualTo(400);
        for (Object empty : new Object[]{List.of(), null}) {
            Map<String, Object> e = aliq(18, "8506", null, null);
            e.put("ufs", empty);
            Resp r = http.post(FRONTEIRA + "/regras", admin, body(e));
            assertThat(r.status()).as(r.raw()).isEqualTo(200);
            assertThat(jdbc.queryForObject("SELECT ufs FROM fronteira_rules WHERE id = ?", String.class, r.body().get("id").asText())).isNull();
            assertThat(ruleFromList(r.body().get("id").asText()).get("ufs").toString()).isEqualTo("[]");
        }
        List<String> all = List.of("AC", "AL", "AP", "AM", "BA", "CE", "DF", "ES", "GO", "MA", "MT", "MS", "MG", "PA", "PB", "PR", "PE", "PI", "RJ", "RN", "RS", "RO", "RR", "SC", "SP", "SE", "TO");
        Resp r27 = http.post(FRONTEIRA + "/regras", admin, body(aliq(18, "8507", all, null)));
        assertThat(r27.status()).as(r27.raw()).isEqualTo(200);
        assertThat(r27.body().get("ufs")).hasSize(27);
        Resp put = http.put(FRONTEIRA + "/regras/" + id, admin, body(aliq(18, "8504", null, null)));
        assertThat(put.status()).as(put.raw()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT ufs FROM fronteira_rules WHERE id = ?", String.class, id)).isNull();
        // CT-13 AGREGACAO
        Map<String, Object> ag = new LinkedHashMap<>();
        ag.put("kind", "AGREGACAO");
        ag.put("ncm", "2203");
        ag.put("agregacao", 20);
        ag.put("fundamento", "teste qa");
        ag.put("regiaoOrigem", "SUL_SUDESTE");
        ag.put("ufs", List.of("BA"));
        Resp ba = http.post(FRONTEIRA + "/regras", admin, body(ag));
        assertThat(ba.status()).as(ba.raw()).isEqualTo(400);
        assertThat(ba.code()).isEqualTo("error.fronteira.rule.invalid");
        assertThat(ba.message()).contains("a UF BA não é da região de origem escolhida (Sul/Sudeste)");
        ag.put("ufs", List.of("MG", "SP"));
        assertThat(http.post(FRONTEIRA + "/regras", admin, body(ag)).status()).isEqualTo(200);
        ag.put("regiaoOrigem", "DEMAIS");
        ag.put("ufs", List.of("RN"));
        assertThat(http.post(FRONTEIRA + "/regras", admin, body(ag)).status()).isEqualTo(200);
        ag.put("ufs", List.of("MG"));
        assertThat(http.post(FRONTEIRA + "/regras", admin, body(ag)).status()).as("MG em DEMAIS").isEqualTo(400);
        ag.remove("regiaoOrigem");
        ag.put("ufs", List.of("BA", "MG"));
        assertThat(http.post(FRONTEIRA + "/regras", admin, body(ag)).status()).isEqualTo(200);
        Map<String, Object> geral = aliq(18, "8504", List.of("MG"), null);
        assertThat(http.post(FRONTEIRA + "/regras/geral", admin, json.writeValueAsString(geral)).status()).as("regra geral so da plataforma").isIn(403, 404);
    }

    // ---- CT-09 a CT-11, CT-15 --------------------------------------------------------------------------------------------

    /** Linhas do extrato: 1 F-MG 6102, 2 F-RN 6102, 3 F-RN 6910, 4 sem XML (extrato RN); entrada sem cobranca F-RN 6102. */
    private void seedTop() {
        LocalDateTime day = LocalDateTime.of(2026, 12, 10, 10, 0);
        itemRow(note(f, "301", day, "MG"), 1, "85044010", "6102", "70");
        itemRow(note(f, "302", day, "RN"), 1, "85044010", "6102", "120");
        itemRow(note(f, "303", day, "RN"), 1, "85044010", "6910", "120");
        itemRow(note(f, "309", day, "RN"), 1, "85044010", "6102", "120");
        Timestamp at = Timestamp.valueOf(NOW);
        String extract = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, imported_at, imported_by, deleted, created_by,"
                + " created_date) VALUES (?, ?, '2026-12', '0001', ?, 'qa', 0, 'qa', ?)", extract, f, at, at);
        String[][] rows = {{"301", "MG"}, {"302", "RN"}, {"303", "RN"}, {"999", "RN"}};
        for (int i = 0; i < rows.length; i++) {
            jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                            + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, ?, ?, '10/12/2026', ?, ?, 1000.00, 100.00, ?, 0, 'qa', ?)",
                    UUID.randomUUID().toString(), extract, i + 1, "R" + (i + 1), rows[i][0], rows[i][1], CNPJ_A, at);
        }
    }

    private List<Integer> ints(JsonNode a) {
        List<Integer> out = new ArrayList<>();
        a.forEach(n -> out.add(n.asInt()));
        return out;
    }

    @Test
    void ct09ct10ct11TopFilterByUf() throws Exception {
        seedTop();
        modal();
        JsonNode plain = report(null);
        assertThat(plain.get("cfopFilter") == null || plain.get("cfopFilter").isNull()).as("sem cfops e ufs o bloco e null").isTrue();
        JsonNode rn = report("ufs=RN");
        JsonNode sel = rn.get("cfopFilter");
        assertThat(ints(sel.get("matchingLines")).toString()).as(sel.toString()).isEqualTo("[2, 3, 4]");
        assertThat(sel.get("matchingUncharged")).hasSize(1);
        assertThat(sel.get("linesWithoutXml").asInt()).isEqualTo(1);
        assertThat(sel.get("ufs").toString()).isEqualTo("[\"RN\"]");
        assertThat(sel.get("cfops")).isEmpty();
        assertThat(uncharged(plain, "309").get("documentId").asText()).isEqualTo(sel.get("matchingUncharged").get(0).asText());
        JsonNode both = report("ufs=RN&cfops=2102");
        assertThat(ints(both.get("cfopFilter").get("matchingLines")).toString()).isEqualTo("[2]");
        assertThat(both.get("cfopFilter").get("matchingUncharged")).hasSize(1);
        assertThat(both.get("cfopFilter").get("linesWithoutXml").asInt()).as("linha de RN sem XML: aviso, nunca casa com CFOP").isEqualTo(1);
        JsonNode cfopOnly = report("cfops=2102");
        assertThat(ints(cfopOnly.get("cfopFilter").get("matchingLines")).toString()).isEqualTo("[1, 2]");
        assertThat(cfopOnly.get("cfopFilter").get("ufs")).isEmpty();
        JsonNode norm = report("ufs=mg,%20MG%20,RN");
        assertThat(norm.get("cfopFilter").get("ufs").toString()).isEqualTo("[\"MG\",\"RN\"]");
        assertThat(report("ufs=RN&ufs=MG").get("cfopFilter").get("ufs").toString()).isEqualTo("[\"MG\",\"RN\"]");
        assertThat(ints(norm.get("cfopFilter").get("matchingLines")).toString()).isEqualTo("[1, 2, 3, 4]");
        for (String q : new String[]{"ufs=RN", "ufs=RN&cfops=2102", "ufs=MG,RN", "ufs=BA"}) {
            ObjectNode a = (ObjectNode) report(q).deepCopy();
            ObjectNode c = (ObjectNode) plain.deepCopy();
            a.remove("cfopFilter");
            c.remove("cfopFilter");
            assertThat(a.toString()).as("CT-11 " + q).isEqualTo(c.toString());
        }
        JsonNode ba = report("ufs=BA").get("cfopFilter");
        assertThat(ba.get("matchingLines")).isEmpty();
        assertThat(ba.get("totals").get("notes").asInt()).isZero();
        System.out.println("QA-TOTALS ufs=RN " + sel.get("totals"));
        Resp xx = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P + "&ufs=XX", admin);
        assertThat(xx.status()).isEqualTo(400);
        assertThat(xx.code()).isEqualTo("error.ufFilter.invalid");
        assertThat(xx.message()).isEqualTo("UF XX inválida no filtro - use a sigla do estado (ex.: MG).");
        assertThat(xx.body().get("value").asText()).isEqualTo("XX");
        for (String evil : new String[]{"%27%20OR%201%3D1--", "M%25", "MG%0D%0AX-Evil:1", "EX", "MGG"}) {
            Resp r = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + P + "&ufs=" + evil, admin);
            assertThat(r.status()).as(evil + " " + r.raw()).isEqualTo(400);
            assertThat(r.raw()).as("CRLF so aparece escapado no JSON (nunca como quebra de linha crua)").doesNotContain("\r", "\n");
        }
        JsonNode empty = report("ufs=").get("cfopFilter");
        assertThat(empty == null || empty.isNull()).isTrue();
    }

    @Test
    void ct15MonthTurnInRecife() throws Exception {
        modal();
        itemRow(note(f, "401", LocalDateTime.of(2026, 12, 31, 23, 30), "MG"), 1, "85044010", "6102", "70");
        itemRow(note(f, "402", LocalDateTime.of(2027, 1, 1, 0, 10), "MG"), 1, "85044010", "6102", "70");
        JsonNode r = report("ufs=MG");
        assertThat(r.get("cfopFilter").get("matchingUncharged")).hasSize(1);
        assertThat(uncharged(r, "401").get("documentId").asText()).isEqualTo(r.get("cfopFilter").get("matchingUncharged").get(0).asText());
        Resp jan = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=2027-01&ufs=MG", admin);
        assertThat(jan.status()).isEqualTo(200);
        assertThat(jan.body().get("cfopFilter").get("matchingUncharged")).hasSize(1);
        assertThat(jan.body().get("semCobranca").toString()).contains("402").doesNotContain("\"401\"");
    }

    // ---- CT-14 busca -----------------------------------------------------------------------------------------------------

    @Test
    void ct14SearchWithUfsAndUfsDoMes() throws Exception {
        LocalDateTime day = LocalDateTime.of(2026, 12, 10, 10, 0);
        itemRow(note(f, "501", day, "MG"), 1, "85044010", "6102", "70");
        itemRow(note(f, "502", day, "MG"), 1, "85044010", "6102", "70");
        itemRow(note(f, "503", day, "BA"), 1, "85044010", "6102", "120");
        modal();
        Map<String, Object> rule = new LinkedHashMap<>(aliq(18, "8504", null, null));
        String url = FRONTEIRA + "/regras/itens?companyId=" + f + "&periodo=" + P;
        Resp all = http.post(url, admin, json.writeValueAsString(rule));
        assertThat(all.status()).as(all.raw()).isEqualTo(200);
        assertThat(all.body().get("ufsDoMes").toString()).isEqualTo("[{\"uf\":\"MG\",\"itens\":2},{\"uf\":\"BA\",\"itens\":1}]");
        assertThat(all.body().get("itens")).hasSize(3);
        rule.put("ufs", List.of("BA"));
        Resp ba = http.post(url, admin, json.writeValueAsString(rule));
        assertThat(ba.body().get("itens")).hasSize(1);
        assertThat(ba.body().get("itens").get(0).get("uf").asText()).isEqualTo("BA");
        assertThat(ba.body().get("ufsDoMes").toString()).as("ufsDoMes ignora o proprio criterio de UF").isEqualTo("[{\"uf\":\"MG\",\"itens\":2},{\"uf\":\"BA\",\"itens\":1}]");
        rule.put("ufs", List.of("MG"));
        rule(rule);
        assertThat(value("501")).isEqualByComparingTo("110.00");
        assertThat(value("503")).isEqualByComparingTo("85.00");
        rule.put("ufs", List.of("XX"));
        Resp bad = http.post(url, admin, json.writeValueAsString(rule));
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.code()).isEqualTo("error.fronteira.rule.invalid");
        rule.remove("ufs");
        assertThat(http.post(url, admin, json.writeValueAsString(rule)).body().has("ufsDoMes")).isTrue();
    }

    // ---- CT-16, CT-17 + acesso ---------------------------------------------------------------------------------------------

    @Test
    void ct16ct17IsolationBlockedAndAccess() throws Exception {
        seedTop();
        modal();
        String path = FRONTEIRA + "?companyId=" + f + "&periodo=" + P + "&ufs=MG";
        Resp other = http.get(path, adminE2);
        assertThat(other.status()).isEqualTo(404);
        assertThat(other.raw()).doesNotContain("301", "Fornecedor", CNPJ_A);
        Resp otherSearch = http.post(FRONTEIRA + "/regras/itens?companyId=" + f + "&periodo=" + P, adminE2, json.writeValueAsString(aliq(18, "8504", List.of("MG"), null)));
        assertThat(otherSearch.status()).isEqualTo(404);
        assertThat(otherSearch.raw()).doesNotContain("301", "ufsDoMes");
        assertThat(http.get(path, null).status()).isEqualTo(401);
        assertThat(http.get(FRONTEIRA + "?companyId=" + g + "&periodo=" + P + "&ufs=MG", fiscal1).status()).as("fora da carteira").isEqualTo(404);
        assertThat(http.get(path, fiscal1).status()).isEqualTo(200);
        Map<String, Object> mine = aliq(18, "8504", List.of("MG"), null);
        mine.put("companyId", f);
        assertThat(http.post(FRONTEIRA + "/regras", adminE2, json.writeValueAsString(mine)).status()).isEqualTo(404);
        itemRow(note(z, "1", LocalDateTime.of(2026, 12, 3, 10, 0), "MG"), 1, "85044010", "6102", "70");
        assertThat(http.get(FRONTEIRA + "?companyId=" + z + "&periodo=" + P + "&ufs=MG", adminZ).status()).isEqualTo(200);
        Resp search = http.post(FRONTEIRA + "/regras/itens?companyId=" + z + "&periodo=" + P, adminZ, json.writeValueAsString(aliq(18, "8504", List.of("MG"), null)));
        assertThat(search.status()).as(search.raw()).isEqualTo(200);
        assertThat(search.body().get("ufsDoMes")).hasSize(1);
        Map<String, Object> blocked = aliq(18, "8504", List.of("MG"), null);
        blocked.put("companyId", z);
        Resp save = http.post(FRONTEIRA + "/regras", adminZ, json.writeValueAsString(blocked));
        assertThat(save.status()).as(save.raw()).isIn(402, 403);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_rules WHERE company_id = ?", Integer.class, z)).isZero();
    }

    // ---- helpers -------------------------------------------------------------------------------------------------------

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

    private void itemRow(String document, int number, String ncm, String cfop, String credit) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                        + " goods_origin, icms_rate, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, 1000, '0', 7, ?, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, "P-" + number, ncm, cfop, cfop, new BigDecimal(credit));
    }
}
