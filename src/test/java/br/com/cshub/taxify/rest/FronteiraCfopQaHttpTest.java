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
 * QA da Fronteira com CFOP na regra (spec 2026-12-28, Q-01 e Q-03) por HTTP real: servidor em porta aleatoria, cliente
 * java.net.http, MySQL local. As contas da spec (CT-01 a CT-14) saem do relatorio {@code GET /fronteira}; a busca
 * {@code POST /fronteira/regras/itens} (CT-15 a CT-23) e conferida contra o proprio relatorio (R-01); a Entrega C (CFOP
 * efetivo da nota retificada decide o tratamento) tem notas retificadas com e sem mudanca de CFOP. Dados ficticios
 * (@exemplo.test, CNPJ ficticio valido), apagados no fim; um @AfterEach varre os logs atras de dado sensivel.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=it.qacfr.csadmin",
        "taxify.platform.firm-id=" + FronteiraCfopQaHttpTest.PLATFORM_FIRM
})
class FronteiraCfopQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000cf0a1";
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
        it = new ReformItSupport(null, json, jdbc, passwordEncoder, NOW, "qacfr");
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).as("JDBC URL").startsWith("jdbc:mysql://localhost:");
        System.out.println("QA-JDBC-URL " + url.replaceAll("\\?.*", ""));
        http = new FronteiraQaHttp(port, json);

        it.removeFirm(PLATFORM_FIRM);
        it.rawFirm(PLATFORM_FIRM, "CS Hub (teste QA)", null);
        it.user(PLATFORM_FIRM, "it.qacfr.csadmin", "ADMIN", null);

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
        csadmin = http.token(it, "it.qacfr.csadmin");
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
                    }
                }
                it.removeAll();
                it.removeFirm(PLATFORM_FIRM);
            }
        }
    }

    // ================================================================== Q-01: the spec's accounts through GET /fronteira

    @Test
    void specAccountsCt01ToCt14OverTheReport() throws Exception {
        seedCalcNotes();

        // baseline: only the modal rate - 1.000,00 x 20,5% - 70,00 = 135,00 everywhere (the 6202 is a devolution)
        modal();
        assertThat(value("101")).isEqualByComparingTo("135.00");
        assertThat(treatment("101")).isEqualTo("SEM_ENCERRAMENTO");

        // CT-01 / CT-02
        reset();
        String a = rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("2102"), "fundamento", "Exemplo ficticio"));
        assertThat(value("101")).as("CT-01 6102 -> entrada 2102 casa").isEqualByComparingTo("110.00");
        assertThat(value("102")).as("CT-02 6101 -> entrada 2101 nao casa").isEqualByComparingTo("135.00");
        // CA-08: the memory says which CFOP matched, and the scope cites the CFOP
        JsonNode item = item("101");
        List<String> memory = lines(item.get("memoria"));
        assertThat(memory).anyMatch(line -> line.equals(
                "Regra por CFOP: o item tem fornecedor 6102, efetivo 6102, entrada 2102; a regra vale para 2102; casou com 2102"));
        assertThat(memory).anyMatch(line -> line.contains("Alíquota interna de PE: 18,00%") && line.contains("CFOP 2102"));
        assertThat(lines(item("102").get("memoria"))).noneMatch(line -> line.startsWith("Regra por CFOP"));
        assertThat(item.get("regras").toString()).contains(a);

        // CT-03: the supplier's own CFOP in the rule
        reset();
        rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("6102"), "fundamento", "x"));
        assertThat(value("101")).as("CT-03").isEqualByComparingTo("110.00");
        assertThat(value("102")).isEqualByComparingTo("135.00");

        // CT-04: rectified note, supplier 6102, effective 2910 - the rule [2910] matches by the effective CFOP
        reset();
        rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("2910"), "fundamento", "x"));
        assertThat(value("104")).as("CT-04 casa pelo efetivo").isEqualByComparingTo("110.00");
        assertThat(treatment("104")).isEqualTo("SEM_ENCERRAMENTO");
        assertThat(lines(item("104").get("memoria"))).anyMatch(line -> line.contains("fornecedor 6102, efetivo 2910, entrada 2910")
                && line.contains("casou com 2910"));
        assertThat(value("103")).as("a bonificacao 6910 tambem casa pela entrada 2910").isEqualByComparingTo("110.00");
        assertThat(value("101")).as("6102 nao casa com [2910]").isEqualByComparingTo("135.00");

        // CT-05: X (global, NCM 8504, 18%) x Y (company, NCM 8504, CFOP 2102, 12%) -> Y: 1000 x 12% - 70 = 50
        reset();
        globalRule(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "fundamento", "x"));
        rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 12, "cfops", List.of("2102"), "fundamento", "x"));
        assertThat(value("101")).as("CT-05 vence Y").isEqualByComparingTo("50.00");
        assertThat(value("102")).as("CT-05 entrada 2101: so X casa").isEqualByComparingTo("110.00");

        // CT-06: X (NCM 8504, 18%) x Z (company, no NCM, CFOP 2102, 17%): the NCM is stronger; NCM 3004 only Z
        reset();
        globalRule(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "fundamento", "x"));
        rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "aliquota", 17, "cfops", List.of("2102"), "fundamento", "x"));
        assertThat(value("101")).as("CT-06 vence X (NCM)").isEqualByComparingTo("110.00");
        assertThat(value("105")).as("CT-06 NCM 3004: so Z, 1000 x 17% - 70").isEqualByComparingTo("100.00");

        // CT-07: OR between the CFOPs of the list
        reset();
        rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("2102", "2910"), "fundamento", "x"));
        assertThat(value("101")).isEqualByComparingTo("110.00");
        assertThat(value("103")).isEqualByComparingTo("110.00");
        assertThat(value("102")).as("6101 nao casa").isEqualByComparingTo("135.00");

        // CT-08: same score - the newest wins (19% -> 120,00)
        reset();
        String older = rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("2102"), "fundamento", "x"));
        String newer = rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 19, "cfops", List.of("2102"), "fundamento", "x"));
        jdbc.update("UPDATE fronteira_rules SET created_date = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 9, 0)), older);
        jdbc.update("UPDATE fronteira_rules SET created_date = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.of(2026, 12, 2, 9, 0)), newer);
        assertThat(value("101")).as("CT-08").isEqualByComparingTo("120.00");

        // CT-10: item without CFOP never matches a rule with CFOP
        reset();
        rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("2102"), "fundamento", "x"));
        assertThat(value("106")).as("CT-10 sem CFOP: vale a modal").isEqualByComparingTo("135.00");

        // CT-11: validity until 15/12 (the day of issue, inclusive): 15/12 23:59:59 matches, 16/12 00:00:01 does not
        reset();
        Map<String, Object> dated = new LinkedHashMap<>(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18,
                "cfops", List.of("2102"), "fundamento", "x"));
        dated.put("validUntil", "2026-12-15");
        rule(admin, dated);
        assertThat(value("108")).as("CT-11 15/12").isEqualByComparingTo("110.00");
        assertThat(value("109")).as("CT-11 16/12").isEqualByComparingTo("135.00");

        // CT-13 / CA-15 and the devolution (CT-14): a FORMULA with CFOP 2202 never makes a devolution be charged
        reset();
        rule(admin, Map.of("kind", "FORMULA", "descricao", "qa", "formula", "valor_produto * 0.5", "cfops", List.of("2202"), "fundamento", "x"));
        assertThat(treatment("107")).as("CT-14").isEqualTo("SEM_ANTECIPACAO");
        assertThat(value("107")).isEqualByComparingTo("0.00");
        assertThat(item("107").get("regras")).as("a regra nao e usada").isEmpty();
        assertThat(value("101")).as("a formula [2202] nao pega a compra").isEqualByComparingTo("135.00");

        // FORMULA and ST_MVA with CFOP (the rule kinds go through the same predicate)
        reset();
        rule(admin, Map.of("kind", "FORMULA", "descricao", "qa", "formula", "valor_produto * 0.1", "cfops", List.of("2102"), "fundamento", "x"));
        assertThat(value("101")).as("formula [2102]").isEqualByComparingTo("100.00");
        assertThat(value("102")).isEqualByComparingTo("135.00");
        assertThat(lines(item("101").get("memoria"))).anyMatch(line -> line.startsWith("Regra por CFOP"));
        reset();
        rule(admin, Map.of("kind", "ST_MVA", "ncm", "8504", "mva", 40, "cfops", List.of("2102"), "fundamento", "x"));
        assertThat(treatment("101")).as("ST so onde o CFOP casa").isEqualTo("ST");
        assertThat(treatment("102")).isEqualTo("SEM_ENCERRAMENTO");
        // hand account: MVA ajustada = 1,4 x (1 - 0,07) / (1 - 0,205) - 1 = 0,63773585; base 1637,7358; x 20,5% - 70 = 265,74
        assertThat(value("101")).isBetween(new BigDecimal("265.60"), new BigDecimal("265.90"));
        System.out.println("QA-ST valor=" + value("101"));
    }

    /** Entrega C: the rectified note's effective CFOP decides the treatment; a note that is not rectified calculates as before. */
    @Test
    void rectifiedNoteDecidesTheTreatmentByTheEffectiveCfop() throws Exception {
        seedCalcNotes();
        modal();

        // 6102 -> 2556 (uso e consumo): the treatment changes, with the memory saying which CFOP decided
        assertThat(treatment("110")).isEqualTo("USO_CONSUMO");
        assertThat(lines(item("110").get("memoria"))).anyMatch(line ->
                line.equals("CFOP de entrada 2556, do CFOP efetivo da nota retificada 2556 (o fornecedor emitiu 6102) - decide o tratamento"));
        assertThat(value("110")).as("diferencial 1000 x 20,5% - 70").isEqualByComparingTo("135.00");
        // rectified but the CFOP did not change: as before (supplier's 6102 -> sem encerramento)
        assertThat(treatment("111")).isEqualTo("SEM_ENCERRAMENTO");
        assertThat(lines(item("111").get("memoria"))).noneMatch(line -> line.contains("nota retificada"));
        // not rectified (a stale effective CFOP in the item): never used
        assertThat(treatment("112")).isEqualTo("SEM_ENCERRAMENTO");
        assertThat(lines(item("112").get("memoria"))).noneMatch(line -> line.contains("nota retificada"));
        // rectified to a devolution CFOP: sem antecipacao
        assertThat(treatment("113")).isEqualTo("SEM_ANTECIPACAO");
        assertThat(value("113")).isEqualByComparingTo("0.00");
        assertThat(treatment("101")).as("a nota comum nao muda").isEqualTo("SEM_ENCERRAMENTO");

        // a rule with CFOP [2556] and one with [6102] both match the rectified item (effective / supplier)
        reset();
        rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("2556"), "fundamento", "x"));
        assertThat(value("110")).isEqualByComparingTo("110.00");
        assertThat(value("112")).as("nao retificada: o 2556 gravado nao conta como entrada, mas e o efetivo do item").isNotNull();
        System.out.println("QA-ENTREGA-C n112 (nao retificada, efetivo 2556 gravado) com regra [2556]: " + value("112") + " " + treatment("112"));
    }

    // ================================================================== B-01 over HTTP: CRUD and validation

    @Test
    void ruleCrudValidationAndNormalization() throws Exception {
        Map<String, Object> base = new LinkedHashMap<>(Map.of("companyId", f, "kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18,
                "fundamento", "Exemplo ficticio"));

        // CT-09 / CA-01
        JsonNode dirty = createOk(base, List.of("2.102", "6102", "6102"));
        assertThat(dirty.get("cfops").toString()).isEqualTo("[\"2102\",\"6102\"]");
        assertThat(cfopsInDb(dirty.get("id").asText())).isEqualTo("2102,6102");
        assertThat(createOk(base, List.of("6.102", "6102")).get("cfops").toString()).isEqualTo("[\"6102\"]");
        JsonNode spaced = createOk(base, List.of(" 2102 "));
        assertThat(spaced.get("cfops").toString()).isEqualTo("[\"2102\"]");
        assertThat(cfopsInDb(spaced.get("id").asText())).isEqualTo("2102");
        JsonNode unsorted = createOk(base, List.of("6910", "2102", "5949"));
        assertThat(cfopsInDb(unsorted.get("id").asText())).isEqualTo("2102,5949,6910");
        for (Object empty : new Object[]{List.of(), null}) {
            JsonNode saved = createOk(base, empty == null ? null : List.of());
            assertThat(saved.get("cfops").isArray()).isTrue();
            assertThat(saved.get("cfops")).isEmpty();
            assertThat(cfopsInDb(saved.get("id").asText())).as("nunca string vazia").isNull();
        }
        Map<String, Object> noField = new LinkedHashMap<>(base);
        JsonNode omitted = http.post(FRONTEIRA + "/regras", admin, json.writeValueAsString(noField)).body();
        assertThat(omitted.get("cfops")).isEmpty();

        // CA-02 / CT-09: "610" -> 400 with the documented message, nothing saved
        int before = count();
        Resp short3 = create(base, List.of("610"));
        assertThat(short3.status()).isEqualTo(400);
        assertThat(short3.code()).isEqualTo("error.fronteira.rule.invalid");
        assertThat(short3.message()).contains("CFOP 610 inválido - use 4 dígitos (ex.: 6102).");
        assertThat(short3.body().has("timestamp")).isTrue();
        assertThat(count()).isEqualTo(before);
        Resp long5 = create(base, List.of("61020"));
        assertThat(long5.status()).isEqualTo(400);
        assertThat(long5.message()).contains("61020");

        // 20 distinct pass (99 chars in the column), 21 distinct fail, 21 with a duplicate collapse to 20
        List<String> twenty = IntStream.rangeClosed(1101, 1120).mapToObj(String::valueOf).toList();
        JsonNode max = createOk(base, twenty);
        assertThat(max.get("cfops")).hasSize(20);
        assertThat(cfopsInDb(max.get("id").asText())).hasSize(99);
        List<String> twentyOne = IntStream.rangeClosed(1101, 1121).mapToObj(String::valueOf).toList();
        Resp tooMany = create(base, twentyOne);
        assertThat(tooMany.status()).isEqualTo(400);
        assertThat(tooMany.code()).isEqualTo("error.fronteira.rule.invalid");
        assertThat(tooMany.message()).contains("até 20 CFOPs por regra.");
        List<String> withDuplicate = new ArrayList<>(twenty);
        withDuplicate.add("1101");
        assertThat(createOk(base, withDuplicate).get("cfops")).hasSize(20);
        assertThat(count()).isEqualTo(before + 2);

        // CT-13 / CA-15: ST_MVA and AGREGACAO only with CFOP
        Resp st = http.post(FRONTEIRA + "/regras", admin, json.writeValueAsString(Map.of("companyId", f, "kind", "ST_MVA", "mva", 40,
                "cfops", List.of("2403"), "fundamento", "x")));
        assertThat(st.status()).isEqualTo(400);
        assertThat(st.code()).isEqualTo("error.fronteira.rule.invalid");
        assertThat(st.message()).contains("Uma regra de ST precisa de NCM, CEST ou código do produto.");
        Resp ag = http.post(FRONTEIRA + "/regras", admin, json.writeValueAsString(Map.of("companyId", f, "kind", "AGREGACAO",
                "agregacao", 30, "cfops", List.of("2403"), "fundamento", "x")));
        assertThat(ag.status()).isEqualTo(400);
        assertThat(ag.code()).isEqualTo("error.fronteira.rule.invalid");

        // hostile identifiers: never 5xx, never stored as anything but 4 digits
        List<List<String>> hostile = List.of(List.of("6102'; DROP TABLE fronteira_rules;--"), List.of("%"), List.of("6102\r\n"),
                List.of("61\r\n02"), List.of("＂６１０２"), List.of("x".repeat(5000)), List.of("1 OR 1=1"), List.of("6102,2102"), List.of(""), List.of("\u0000"));
        for (List<String> cfops : hostile) {
            Resp r = create(base, cfops);
            assertThat(r.status()).as(cfops.toString().replace("\r", "\\r").replace("\n", "\\n")).isLessThan(500);
            if (r.status() == 200) {
                assertThat(cfopsInDb(r.body().get("id").asText())).matches("(\\d{4})(,\\d{4})*");
            } else {
                assertThat(r.code()).isEqualTo("error.fronteira.rule.invalid");
            }
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_rules WHERE company_id = ?", Integer.class, f)).isPositive();
        Resp nullElement = http.post(FRONTEIRA + "/regras", admin, "{\"companyId\":\"" + f + "\",\"kind\":\"ALIQUOTA_INTERNA\",\"aliquota\":18,"
                + "\"fundamento\":\"x\",\"cfops\":[null]}");
        assertThat(nullElement.status()).as("null no meio da lista").isLessThan(500);
        Resp wrongType = http.post(FRONTEIRA + "/regras", admin, "{\"companyId\":\"" + f + "\",\"kind\":\"ALIQUOTA_INTERNA\",\"aliquota\":18,"
                + "\"fundamento\":\"x\",\"cfops\":\"6102\"}");
        assertThat(wrongType.status()).as("cfops como texto").isLessThan(500);

        // GET /regras always carries cfops ([] without)
        JsonNode list = http.get(FRONTEIRA + "/regras?companyId=" + f, admin).body();
        for (JsonNode rule : list) {
            assertThat(rule.has("cfops")).isTrue();
            assertThat(rule.get("cfops").isArray()).isTrue();
        }

        // PUT replaces the rule whole: [] and null clear it; an invalid list changes nothing
        String id = dirty.get("id").asText();
        Resp put = http.put(FRONTEIRA + "/regras/" + id, admin, ruleBody(base, List.of("5.102")));
        assertThat(put.status()).isEqualTo(200);
        assertThat(cfopsInDb(id)).isEqualTo("5102");
        Resp bad = http.put(FRONTEIRA + "/regras/" + id, admin, ruleBody(base, List.of("51")));
        assertThat(bad.status()).isEqualTo(400);
        assertThat(cfopsInDb(id)).as("PUT invalido nao grava").isEqualTo("5102");
        assertThat(http.put(FRONTEIRA + "/regras/" + id, admin, ruleBody(base, null)).body().get("cfops")).isEmpty();
        assertThat(cfopsInDb(id)).isNull();

        // CA-09: a checked rule goes back to "a conferir" when only the CFOPs change
        String checked = createOk(base, List.of("2102")).get("id").asText();
        Resp review = http.post(FRONTEIRA + "/regras/" + checked + "/conferencia", admin, null);
        assertThat(review.status()).as(review.raw()).isEqualTo(200);
        assertThat(review.body().get("reviewed").asBoolean()).isTrue();
        JsonNode edited = http.put(FRONTEIRA + "/regras/" + checked, admin, ruleBody(base, List.of("2910"))).body();
        assertThat(edited.get("cfops").toString()).isEqualTo("[\"2910\"]");
        assertThat(edited.get("reviewed").asBoolean()).isFalse();

        // permissions and isolation
        assertThat(http.post(FRONTEIRA + "/regras", null, ruleBody(base, List.of("2102"))).status()).isEqualTo(401);
        assertThat(http.post(FRONTEIRA + "/regras", adminE2, ruleBody(base, List.of("2102"))).status()).as("outro escritorio").isEqualTo(404);
        assertThat(http.post(FRONTEIRA + "/regras", financial, ruleBody(base, List.of("2102"))).status()).isEqualTo(403);
        assertThat(http.post(FRONTEIRA + "/regras", adminZ, ruleBody(Map.of("companyId", z, "kind", "ALIQUOTA_INTERNA", "ncm", "8504",
                "aliquota", 18, "fundamento", "x"), List.of("2102"))).status()).as("bloqueado nao grava").isEqualTo(403);
        assertThat(http.post(FRONTEIRA + "/regras/geral", admin, ruleBody(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18,
                "fundamento", "x"), List.of("2102"))).status()).as("regra geral so da plataforma").isEqualTo(403);
        Resp global = http.post(FRONTEIRA + "/regras/geral", csadmin, ruleBody(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18,
                "fundamento", "x"), List.of("2.910", "2102")));
        assertThat(global.status()).as(global.raw()).isEqualTo(200);
        globalRules.add(global.body().get("id").asText());
        assertThat(global.body().get("cfops").toString()).isEqualTo("[\"2102\",\"2910\"]");
    }

    // ================================================================== Q-03: POST /fronteira/regras/itens

    @Test
    void ruleItemsSearchOverHttp() throws Exception {
        seedCalcNotes();
        seedSearchNotes();
        modal();

        // criteria NCM 8504, no CFOP: the 8504 items of the month, canceled and other NCMs out (CT-15, CT-21)
        JsonNode all = search(f, PERIOD, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504"), null, null, admin);
        List<String> keys = itemKeys(all);
        System.out.println("QA-BUSCA 8504 sem CFOP: " + keys);
        assertThat(all.get("totalItens").asInt()).isEqualTo(keys.size());
        assertThat(keys).doesNotContain("canc/1", "dez-fim/1", "jan/1");
        assertThat(keys).contains("101/1", "102/1", "103/1", "104/1", "107/1");
        assertThat(all.get("itensSemEfeito").asInt()).as("devolucoes 107 e 113 nao mudam").isGreaterThanOrEqualTo(2);

        // order: emission date, number, item
        List<String> dates = new ArrayList<>();
        all.get("itens").forEach(i -> dates.add(i.get("dataEmissao").asText()));
        assertThat(dates).isSorted();

        // CT-16 and the CFOP the calculation compares (supplier, effective or entry)
        assertThat(itemKeys(search(f, PERIOD, rule("ncm", "8504", "cfops", List.of("2.910")), null, null, admin)))
                .containsExactlyInAnyOrder("103/1", "104/1");
        assertThat(itemKeys(search(f, PERIOD, rule("ncm", "8504", "cfops", List.of("6910")), null, null, admin))).containsExactly("103/1");
        assertThat(itemKeys(search(f, PERIOD, rule("ncm", "8504", "cfops", List.of("2102", "2910")), null, null, admin)))
                .as("111 (retificada sem mudar o CFOP), 112 (efetivo gravado, nao retificada) e 120 (extrato) tem entrada 2102; 110 (efetivo 2556) e 113 (2202) nao: a entrada deles e a do efetivo")
                .containsExactlyInAnyOrder("101/1", "103/1", "104/1", "108/1", "109/1", "111/1", "112/1", "120/1");

        // CT-12 / FR-CF-24: CFOPs of the month ignore the CFOP the draft already has; count then CFOP order
        JsonNode withCfop = search(f, PERIOD, rule("ncm", "8504", "cfops", List.of("2910")), null, null, admin);
        assertThat(withCfop.get("cfopsDoMes")).isEqualTo(all.get("cfopsDoMes"));
        List<String> counts = new ArrayList<>();
        int previous = Integer.MAX_VALUE;
        for (JsonNode c : all.get("cfopsDoMes")) {
            assertThat(c.get("tipo").asText()).isIn("FORNECEDOR", "ENTRADA");
            assertThat(c.get("itens").asInt()).isLessThanOrEqualTo(previous);
            previous = c.get("itens").asInt();
            counts.add(c.get("cfop").asText() + ":" + c.get("tipo").asText() + ":" + c.get("itens").asInt());
        }
        System.out.println("QA-BUSCA cfopsDoMes: " + counts);
        int supplier6102 = jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id"
                + " WHERE d.company_id = ? AND d.status <> 'CANCELED' AND i.ncm LIKE '8504%' AND i.cfop = '6102'"
                + " AND d.issue_date >= '2026-12-01' AND d.issue_date < '2027-01-01'", Integer.class, f);
        assertThat(counts).contains("6102:FORNECEDOR:" + supplier6102);

        // the field of the item: retificada, tratamento atual and valor atual (the saved rules only)
        JsonNode first = findItem(all, "104/1");
        assertThat(first.get("retificada").asBoolean()).isTrue();
        assertThat(first.get("cfopFornecedor").asText()).isEqualTo("6102");
        assertThat(first.get("cfopEfetivo").asText()).isEqualTo("2910");
        assertThat(first.get("cfopEntrada").asText()).isEqualTo("2910");
        assertThat(first.get("valorProduto").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(first.get("tratamentoAtual").asText()).isEqualTo("SEM_ENCERRAMENTO");
        assertThat(first.get("valorAtual").decimalValue()).isEqualByComparingTo("135.00");
        assertThat(first.get("semEfeito").asBoolean()).isFalse();
        assertThat(first.get("linhaExtrato").isNull()).isTrue();
        JsonNode devolution = findItem(all, "107/1");
        assertThat(devolution.get("semEfeito").asBoolean()).isTrue();
        assertThat(devolution.get("tratamentoAtual").asText()).isEqualTo("SEM_ANTECIPACAO");
        // FR-CF-20: a line of the extract is found with its number
        JsonNode inExtract = findItem(all, "120/1");
        assertThat(inExtract).as("nota do extrato").isNotNull();
        assertThat(inExtract.get("linhaExtrato").asInt()).isEqualTo(1);

        // R-01: a saved rule with the same criteria is used by the calculation exactly on the items the search shows
        String saved = rule(admin, Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("2102", "2910"), "fundamento", "x"));
        JsonNode report = report(PERIOD);
        List<String> usedByCalc = usedKeys(report, saved);
        JsonNode shown = search(f, PERIOD, rule("ncm", "8504", "cfops", List.of("2102", "2910")), null, null, admin);
        List<String> found = new ArrayList<>();
        for (JsonNode i : shown.get("itens")) {
            if (!i.get("semEfeito").asBoolean()) {
                found.add(i.get("numero").asText() + "/" + i.get("numeroItem").asInt());
            }
        }
        System.out.println("QA-R01 calculo=" + usedByCalc + " busca(sem 'nao muda')=" + found);
        assertThat(usedByCalc).as("R-01: calculo x busca").containsExactlyInAnyOrderElementsOf(found);
        // and the draft was never saved
        int rules = count();
        search(f, PERIOD, rule("ncm", "8504", "cfops", List.of("2102")), null, null, admin);
        assertThat(count()).as("a busca nao grava a regra").isEqualTo(rules);

        // values of the draft are ignored and not validated (a negative rate does not fail), kind may lack a criterion but CFOP
        Map<String, Object> noValues = new LinkedHashMap<>(rule("ncm", "8504", "cfops", List.of("2102")));
        noValues.put("aliquota", -5);
        noValues.put("formula", "isto nao e formula (");
        assertThat(http.post(searchUrl(f, PERIOD, null, null), admin, json.writeValueAsString(noValues)).status()).isEqualTo(200);
        Resp stOnlyCfop = http.post(searchUrl(f, PERIOD, null, null), admin, json.writeValueAsString(Map.of("kind", "ST_MVA", "cfops", List.of("2102"))));
        System.out.println("QA-BUSCA ST_MVA so com CFOP: " + stOnlyCfop.status());

        // CT-11 on the search: validity until 15/12 by the issue date (day inclusive)
        Map<String, Object> dated = new LinkedHashMap<>(rule("ncm", "8504", "cfops", List.of("2102")));
        dated.put("validUntil", "2026-12-15");
        assertThat(itemKeys(search(f, PERIOD, dated, null, null, admin))).contains("108/1").doesNotContain("109/1");

        // CT-17: month turn - 31/12 23:30 in, 01/01 00:10 out, and the exact edge 01/01 00:00:00 out
        assertThat(itemKeys(search(f, PERIOD, rule("ncm", "7777"), null, null, admin))).containsExactlyInAnyOrder("dez-meio/1", "dez-fim/1");
        assertThat(itemKeys(search(f, "2027-01", rule("ncm", "7777"), null, null, admin))).containsExactlyInAnyOrder("jan0/1", "jan/1");
        assertThat(itemKeys(search(f, "2026-11", rule("ncm", "7777"), null, null, admin))).isEmpty();

        // CT-18: paging with the totals of all, size cap 200, default 50, beyond the last page empty
        Map<String, Object> bulk = rule("ncm", "9503");
        JsonNode page2 = search(f, PERIOD, bulk, 2, 100, admin);
        assertThat(page2.get("totalItens").asInt()).isEqualTo(250);
        assertThat(page2.get("itens")).hasSize(50);
        assertThat(search(f, PERIOD, bulk, 0, 500, admin).get("itens")).hasSize(200);
        assertThat(search(f, PERIOD, bulk, 0, 500, admin).get("size").asInt()).isEqualTo(200);
        assertThat(search(f, PERIOD, bulk, null, null, admin).get("size").asInt()).isEqualTo(50);
        assertThat(search(f, PERIOD, bulk, 99, 50, admin).get("itens")).isEmpty();
        assertThat(search(f, PERIOD, bulk, 99, 50, admin).get("totalItens").asInt()).isEqualTo(250);
        for (int[] bad : new int[][]{{-1, 50}, {0, 0}, {0, -3}}) {
            Resp r = http.post(searchUrl(f, PERIOD, bad[0], bad[1]), admin, json.writeValueAsString(bulk));
            System.out.println("QA-BUSCA page=" + bad[0] + " size=" + bad[1] + " -> " + r.status());
            assertThat(r.status()).isLessThan(500);
        }
        // pages do not repeat or lose items
        List<String> walked = new ArrayList<>();
        for (int p = 0; p < 5; p++) {
            walked.addAll(itemKeys(search(f, PERIOD, bulk, p, 60, admin)));
        }
        assertThat(walked).hasSize(250).doesNotHaveDuplicates();

        // errors: CFOP 610, 21 CFOPs, bad period, unknown company
        Resp invalid = http.post(searchUrl(f, PERIOD, null, null), admin, json.writeValueAsString(rule("ncm", "8504", "cfops", List.of("610"))));
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.code()).isEqualTo("error.fronteira.rule.invalid");
        assertThat(invalid.message()).contains("CFOP 610 inválido");
        assertThat(http.post(searchUrl(f, PERIOD, null, null), admin, json.writeValueAsString(rule("cfops",
                IntStream.rangeClosed(1101, 1121).mapToObj(String::valueOf).toList()))).status()).isEqualTo(400);
        assertThat(http.post(searchUrl(f, "2026-13", null, null), admin, json.writeValueAsString(rule("ncm", "8504"))).status()).isEqualTo(400);
        assertThat(http.post(searchUrl(f, "dezembro", null, null), admin, json.writeValueAsString(rule("ncm", "8504"))).status()).isEqualTo(400);
        assertThat(http.post(searchUrl(UUID.randomUUID().toString(), PERIOD, null, null), admin, json.writeValueAsString(rule("ncm", "8504"))).status()).isEqualTo(404);
        for (String hostile : new String[]{"%27%20OR%201=1", "2026-12%0D%0A", "%25", "x'--"}) {
            int status = http.post(FRONTEIRA + "/regras/itens?companyId=" + f + "&periodo=" + hostile, admin, json.writeValueAsString(rule("ncm", "8504"))).status();
            // "2026-12\r\n" is trimmed by the month parser (same as the report): 200 with the month 2026-12 is harmless
            assertThat(status).as(hostile).isIn(hostile.startsWith("2026-12") ? new Integer[]{200, 400} : new Integer[]{400, 404});
        }
        assertThat(http.post(FRONTEIRA + "/regras/itens?companyId=" + f.substring(0, 20) + "%27", admin, json.writeValueAsString(rule("ncm", "8504"))).status())
                .as("id malformado").isLessThan(500);
        // body: the companyId of the body is ignored (the query's is the one used, and the isolation holds)
        Map<String, Object> foreign = new LinkedHashMap<>(rule("ncm", "8504"));
        foreign.put("companyId", b);
        assertThat(http.post(searchUrl(f, PERIOD, null, null), admin, json.writeValueAsString(foreign)).body().get("totalItens").asInt()).isEqualTo(all.get("totalItens").asInt());

        // access: 401, other firm / portfolio 404, profiles like the report
        assertThat(http.post(searchUrl(f, PERIOD, null, null), null, json.writeValueAsString(rule("ncm", "8504"))).status()).isEqualTo(401);
        Resp otherFirm = http.post(searchUrl(f, PERIOD, null, null), adminE2, json.writeValueAsString(rule("ncm", "8504")));
        assertThat(otherFirm.status()).isEqualTo(404);
        assertThat(otherFirm.raw()).doesNotContain("Fornecedor").doesNotContain("Comércio");
        assertThat(http.post(searchUrl(b, PERIOD, null, null), admin, json.writeValueAsString(rule("ncm", "8504"))).status()).isEqualTo(404);
        assertThat(http.post(searchUrl(g, PERIOD, null, null), fiscal1, json.writeValueAsString(rule("ncm", "8504"))).status()).as("fora da carteira").isEqualTo(404);
        assertThat(http.post(searchUrl(g, PERIOD, null, null), admin, json.writeValueAsString(rule("ncm", "8504"))).status()).isEqualTo(200);
        assertThat(http.post(searchUrl(f, PERIOD, null, null), fiscal1, json.writeValueAsString(rule("ncm", "8504"))).status()).isEqualTo(200);
        for (Map.Entry<String, String> profile : Map.of("gestao", management, "financeiro", financial).entrySet()) {
            int reportStatus = http.get(FRONTEIRA + "?companyId=" + f + "&periodo=" + PERIOD, profile.getValue()).status();
            int searchStatus = http.post(searchUrl(f, PERIOD, null, null), profile.getValue(), json.writeValueAsString(rule("ncm", "8504"))).status();
            System.out.println("QA-PERFIL " + profile.getKey() + " relatorio=" + reportStatus + " busca=" + searchStatus);
            assertThat(searchStatus).as(profile.getKey()).isEqualTo(reportStatus);
        }
        // CT-20 / CA-14: a blocked firm reads (200) and does not write
        item(z, "1", "6102", "6102", "85044010", LocalDateTime.of(2026, 12, 3, 10, 0), null, false);
        assertThat(http.post(searchUrl(z, PERIOD, null, null), adminZ, json.writeValueAsString(rule("ncm", "8504"))).status()).isEqualTo(200);
        Resp blockedWrite = http.post(FRONTEIRA + "/regras", adminZ, ruleBody(Map.of("companyId", z, "kind", "ALIQUOTA_INTERNA", "aliquota", 18, "fundamento", "x"), null));
        assertThat(blockedWrite.status()).isEqualTo(403);
        // a company that is not of PE: companyOfPernambuco (400), as the sync route
        jdbc.update("UPDATE companies SET uf = 'SP' WHERE id = ?", g);
        Resp notPe = http.post(searchUrl(g, PERIOD, null, null), admin, json.writeValueAsString(rule("ncm", "8504")));
        assertThat(notPe.status()).isEqualTo(400);
        assertThat(notPe.code()).isEqualTo("error.fronteira.company.not.pe");

        // CT-23: a global rule with CFOP is seen by two firms; each search shows only the company that was opened
        globalRule(Map.of("kind", "ALIQUOTA_INTERNA", "ncm", "8504", "aliquota", 18, "cfops", List.of("2102"), "fundamento", "x"));
        item(b, "1", "6102", "6102", "85044010", LocalDateTime.of(2026, 12, 3, 10, 0), null, false);
        JsonNode ofB = search(b, PERIOD, rule("ncm", "8504", "cfops", List.of("2102")), null, null, adminE2);
        assertThat(ofB.get("totalItens").asInt()).isEqualTo(1);
        assertThat(itemKeys(ofB)).containsExactly("1/1");
        JsonNode ofF = search(f, PERIOD, rule("ncm", "8504", "cfops", List.of("2102")), null, null, admin);
        assertThat(itemKeys(ofF)).doesNotContain("1/1");
        assertThat(report(PERIOD).toString()).contains("CFOP 2102");

        // concurrent clicks: same answer, no error
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                Callable<Integer> call = () -> search(f, PERIOD, rule("ncm", "8504", "cfops", List.of("2102")), null, null, admin).get("totalItens").asInt();
                calls.add(pool.submit(call));
            }
            for (Future<Integer> call : calls) {
                assertThat(call.get()).isEqualTo(ofF.get("totalItens").asInt());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ================================================================== helpers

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

    /** Notes of the spec's accounts (CT-01 to CT-14 and the Entrega C), each with one item of 1.000,00, ICMS 70,00 (7%, origin 0). */
    private void seedCalcNotes() {
        LocalDateTime day = LocalDateTime.of(2026, 12, 10, 10, 0);
        item(f, "101", "6102", "6102", "85044010", day, null, false);
        item(f, "102", "6101", "6101", "85044010", day, null, false);
        item(f, "103", "6910", "6910", "85044010", day, null, false);
        item(f, "104", "6102", "2910", "85044010", day, "xml/retificado.xml", false);
        item(f, "105", "6102", "6102", "30049099", day, null, false);
        item(f, "106", null, null, "85044010", day, null, false);
        item(f, "107", "6202", "6202", "85044010", day, null, false);
        item(f, "108", "6102", "6102", "85044010", LocalDateTime.of(2026, 12, 15, 23, 59, 59), null, false);
        item(f, "109", "6102", "6102", "85044010", LocalDateTime.of(2026, 12, 16, 0, 0, 1), null, false);
        item(f, "110", "6102", "2556", "85044010", day, "xml/retificado.xml", false);
        item(f, "111", "6102", "6102", "85044010", day, "xml/retificado.xml", false);
        item(f, "112", "6102", "2556", "85044010", day, null, false);
        item(f, "113", "6102", "2202", "85044010", day, "xml/retificado.xml", false);
    }

    /** More data for the search: a canceled note, the month turn, a line of the extract, 250 items of the same NCM. */
    private void seedSearchNotes() {
        item(f, "canc", "6102", "6102", "85044010", LocalDateTime.of(2026, 12, 11, 10, 0), null, true);
        item(f, "dez-meio", "6102", "6102", "7777", LocalDateTime.of(2026, 12, 31, 23, 30), null, false);
        item(f, "dez-fim", "6102", "6102", "7777", LocalDateTime.of(2026, 12, 31, 23, 59, 59), null, false);
        item(f, "jan0", "6102", "6102", "7777", LocalDateTime.of(2027, 1, 1, 0, 0, 0), null, false);
        item(f, "jan", "6102", "6102", "7777", LocalDateTime.of(2027, 1, 1, 0, 10), null, false);
        String bulk = note(f, "bulk", LocalDateTime.of(2026, 12, 5, 10, 0), null, false);
        for (int n = 1; n <= 250; n++) {
            itemRow(bulk, n, "95030099", "6102", "6102", "1000.00");
        }
        // the extract (period 2026-12) with the line of note 120 (supplier cnpj of the note)
        String supplier = ReformItSupport.cnpj("92222222", "0001");
        String doc = note(f, "120", LocalDateTime.of(2026, 12, 6, 10, 0), null, false);
        jdbc.update("UPDATE fiscal_documents SET issuer_document = ? WHERE id = ?", supplier, doc);
        itemRow(doc, 1, "85044010", "6102", "6102", "1000.00");
        String extract = UUID.randomUUID().toString();
        Timestamp at = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, imported_at, imported_by, deleted, created_by,"
                + " created_date) VALUES (?, ?, '2026-12', '0001', ?, 'qa', 0, 'qa', ?)", extract, f, at, at);
        jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                        + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, 1, 'R1', '06/12/2026', '120', 'MG', 1000.00, 100.00, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), extract, supplier, at);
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
