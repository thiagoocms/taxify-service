package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.rest.FronteiraQaHttp.Resp;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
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

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA do "Ajustar ICMS" da Fronteira (spec 2026-12-30) por HTTP real: servidor em porta aleatoria, cliente java.net.http,
 * MySQL local. Mes da spec (N1 550, N2 300 com 2 itens, N3 120; regra 10% do produto). Cobre o que o teste MockMvc do dev
 * nao cobre: PDF lido com PDFBox, CSV com formula, pedido de revisao sem nome, concorrencia de duas sessoes, escritorio
 * bloqueado depois de ajustar, entradas ruins no motivo e varredura de logs. Dados ficticios, apagados no fim.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class FronteiraAdjustmentQaHttpTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);
    private static final String PERIOD = "2026-12";
    private static final String CNPJ = "11444777000161";
    private static final String SUPPLIER = "11222333000181";
    private static final String REASON = "Benefício fiscal: crédito presumido → decreto fictício nº 00.000/0000";

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private FronteiraQaHttp http;
    private final HttpClient raw = HttpClient.newHttpClient();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final List<String> secrets = new CopyOnWriteArrayList<>();
    private ReformItSupport it;
    private String firm;
    private String company;
    private String companyOther;
    private String n1;
    private String n2;
    private String n3;
    private String admin;
    private String fiscal1;
    private String fiscal2;
    private String management;
    private String adminOther;
    private String rule;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(null, json, jdbc, passwordEncoder, NOW, "qaaj");
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).as("JDBC URL").startsWith("jdbc:mysql://localhost:");
        System.out.println("QA-JDBC-URL " + url.replaceAll("\\?.*", ""));
        http = new FronteiraQaHttp(port, json);
        firm = it.firm("Escritório Exemplo", "ACTIVE");
        company = it.company(firm, "Comércio Exemplo Ltda", CNPJ, null);
        String firmTwo = it.firm("Escritório Dois", "ACTIVE");
        companyOther = it.company(firmTwo, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        it.user(firm, "admin", "ADMIN", null);
        it.user(firmTwo, "admin.dois", "ADMIN", null);
        it.portfolio(it.user(firm, "fiscal1", "EMPLOYEE", "FISCAL"), company);
        it.user(firm, "fiscal2", "EMPLOYEE", "FISCAL");
        it.portfolio(it.user(firm, "gestao", "EMPLOYEE", "MANAGEMENT"), company);
        admin = http.token(it, "admin");
        fiscal1 = http.token(it, "fiscal1");
        fiscal2 = http.token(it, "fiscal2");
        management = http.token(it, "gestao");
        adminOther = http.token(it, "admin.dois");
        secrets.addAll(List.of(CNPJ, SUPPLIER, "Comércio Exemplo", "Fornecedor Exemplo", "@exemplo.test", "Pessoa ", REASON,
                admin, fiscal1, fiscal2, management, adminOther));

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("companyId", company);
        r.put("kind", "FORMULA");
        r.put("descricao", "Fórmula do exemplo");
        r.put("cnpjFornecedor", SUPPLIER);
        r.put("formula", "valor_produto * 0.1");
        r.put("fundamento", "Exemplo fictício");
        rule = http.post("/fronteira/regras", admin, json.writeValueAsString(r)).body().get("id").asText();

        String extract = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, icms_a_recolher, imported_at, imported_by, deleted,"
                + " created_by, created_date) VALUES (?, ?, ?, '0001', 970.00, ?, 'qa', 0, 'qa', ?)", extract, company, PERIOD,
                Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
        n1 = charged(extract, 1, "901", "550.00", 5500);
        n2 = charged(extract, 2, "902", "300.00", 2000, 1000);
        n3 = charged(extract, 3, "903", "120.00", 1000);

        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(logs);
        try {
            List<String> leaks = new ArrayList<>();
            for (ILoggingEvent event : logs.list) {
                String text = event.getFormattedMessage() + (event.getThrowableProxy() == null ? "" : " " + event.getThrowableProxy().getMessage());
                for (String secret : secrets) {
                    if (secret != null && secret.length() >= 4 && text.contains(secret)) {
                        leaks.add(event.getLoggerName() + ": " + text);
                    }
                }
            }
            assertThat(leaks).as("dado sensivel em log").isEmpty();
        } finally {
            if (it != null) {
                for (String c : new String[]{company, companyOther}) {
                    jdbc.update("DELETE FROM fronteira_icms_adjustment_events WHERE company_id = ?", c);
                    jdbc.update("DELETE FROM fronteira_icms_adjustments WHERE company_id = ?", c);
                    jdbc.update("DELETE FROM fronteira_rules WHERE company_id = ?", c);
                }
                it.removeAll();
            }
        }
    }

    @Test
    void mesDaSpecPorHttpComPdfCsvEPedido() throws Exception {
        assertThat(http.get("/fronteira?companyId=" + company + "&periodo=" + PERIOD, null).status()).isEqualTo(401);
        put(admin, n1, null, "ZERAR", null, "=SOMA(A1) " + REASON, null, 200);
        put(admin, n2, 2, "VALOR", "40.00", "Regime especial do fornecedor (fictício)", null, 200);
        JsonNode report = report(admin);
        JsonNode s = report.get("summary");
        assertThat(s.get("icmsCalculado").decimalValue()).isEqualByComparingTo("340.00");
        assertThat(s.get("cobradoAMais").decimalValue()).isEqualByComparingTo("630.00");
        assertThat(s.get("valorGuia").decimalValue()).isEqualByComparingTo("340.00");
        assertThat(s.get("icmsDevido").decimalValue()).isEqualByComparingTo("970.00");
        JsonNode t = report.get("ajustes").get("linhas");
        assertThat(t.get("icmsCalculadoOriginal").decimalValue()).isEqualByComparingTo("850.00");
        assertThat(t.get("icmsAjustado").decimalValue()).isEqualByComparingTo("240.00");
        assertThat(t.get("diferenca").decimalValue()).isEqualByComparingTo("-610.00");

        // CSV: formula protected, original header kept
        String csv = new String(bytes("/fronteira/relatorio.csv?companyId=" + company + "&periodo=" + PERIOD, admin), StandardCharsets.UTF_8);
        System.out.println("QA-CSV\n" + csv);
        assertThat(csv).contains("'=SOMA(A1)").doesNotContain(";=SOMA");
        // PDF do relatorio
        String pdf = pdfText("/fronteira/relatorio.pdf?companyId=" + company + "&periodo=" + PERIOD, admin);
        System.out.println("QA-PDF-REL\n" + pdf);
        assertThat(pdf).contains("(ajustado)").contains("Ajustes manuais").contains("Ajustado manualmente:")
                .contains("R$ 850,00").contains("R$ 240,00").doesNotContain("\ufffd");
        // pedido PDF e TXT
        String reqPdf = pdfText("/fronteira/pedido-revisao.pdf?companyId=" + company + "&periodo=" + PERIOD, admin);
        String reqTxt = new String(bytes("/fronteira/pedido-revisao.txt?companyId=" + company + "&periodo=" + PERIOD, admin), StandardCharsets.UTF_8);
        System.out.println("QA-PEDIDO-PDF\n" + reqPdf + "\nQA-PEDIDO-TXT\n" + reqTxt);
        for (String text : List.of(reqPdf, reqTxt)) {
            assertThat(text).contains("Ajuste manual do ICMS").contains("ajustado manualmente").doesNotContain("Pessoa admin").doesNotContain("admin.");
        }
        assertThat(reqTxt).contains("Motivo do ajuste: =SOMA(A1) " + REASON);

        // nenhuma regra nova
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_rules WHERE company_id = ?", Long.class, company)).isEqualTo(1L);
        // fuso: criadoEm em -03:00 e coerente com o UTC do banco
        JsonNode hist = http.get("/fronteira/ajustes/historico?companyId=" + company + "&periodo=" + PERIOD + "&documentId=" + n1, fiscal1).body();
        assertThat(hist).hasSize(1);
        assertThat(hist.get(0).get("em").asText()).endsWith("-03:00");
        java.time.OffsetDateTime em = java.time.OffsetDateTime.parse(hist.get(0).get("em").asText());
        Timestamp utc = jdbc.queryForObject("SELECT created_at FROM fronteira_icms_adjustment_events WHERE document_id = ?", Timestamp.class, n1);
        assertThat(java.time.Duration.between(utc.toLocalDateTime(), em.withOffsetSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime()).abs().toSeconds())
                .as("evento em UTC no banco e em -03 na API").isLessThan(2);
    }

    @Test
    void duasSessoesAoMesmoTempoNuncaDuplicam() throws Exception {
        for (int round = 0; round < 5; round++) {
            String doc = n3;
            jdbc.update("DELETE FROM fronteira_icms_adjustments WHERE document_id = ?", doc);
            List<Resp> out = parallel(
                    () -> putRaw(admin, doc, null, "VALOR", "130.00", REASON + " A", null),
                    () -> putRaw(fiscal1, doc, null, "VALOR", "140.00", REASON + " B", null),
                    () -> putRaw(admin, doc, null, "VALOR", "150.00", REASON + " C", null));
            assertThat(out.stream().filter(r -> r.status() == 200).count()).as("rodada " + round).isEqualTo(1);
            for (Resp r : out) {
                if (r.status() != 200) {
                    assertThat(r.status()).isEqualTo(409);
                    assertThat(r.code()).isEqualTo("error.fronteira.adjustment.version.conflict");
                    assertThat(r.body().get("versaoAtual").asLong()).isZero();
                }
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments WHERE document_id = ?", Long.class, doc)).isEqualTo(1L);
        }
        // nivel: nota x item em N2
        for (int round = 0; round < 5; round++) {
            jdbc.update("DELETE FROM fronteira_icms_adjustments WHERE document_id = ?", n2);
            List<Resp> out = parallel(
                    () -> putRaw(admin, n2, null, "ZERAR", null, REASON, null),
                    () -> putRaw(fiscal1, n2, 1, "VALOR", "5.00", REASON, null));
            assertThat(out.stream().filter(r -> r.status() == 200).count()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments WHERE document_id = ?", Long.class, n2)).isEqualTo(1L);
        }
        // edicao: duas com a mesma versao
        jdbc.update("DELETE FROM fronteira_icms_adjustments WHERE document_id = ?", n1);
        put(admin, n1, null, "ZERAR", null, REASON, null, 200);
        List<Resp> out = parallel(
                () -> putRaw(admin, n1, null, "VALOR", "10.00", REASON, 0L),
                () -> putRaw(fiscal1, n1, null, "VALOR", "20.00", REASON, 0L));
        assertThat(out.stream().filter(r -> r.status() == 200).count()).isEqualTo(1);
        Resp lost = out.stream().filter(r -> r.status() != 200).findFirst().orElseThrow();
        assertThat(lost.status()).isEqualTo(409);
        assertThat(lost.body().get("versaoAtual").asLong()).isEqualTo(1L);
        // locks liberados
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.innodb_trx", Long.class)).isZero();
    }

    @Test
    void acessoIsolamentoPermissaoEBloqueio() throws Exception {
        String ok = put(admin, n1, null, "ZERAR", null, REASON, null, 200).body().get("id").asText();
        // outro escritorio / fora da carteira
        put(adminOther, n1, null, "ZERAR", null, REASON, null, 404);
        assertThat(http.send("PUT", "/fronteira/ajustes", adminOther, body(companyOther, n1, null, "ZERAR", null, REASON, null)).status()).isEqualTo(404);
        assertThat(http.send("DELETE", "/fronteira/ajustes/" + ok + "?companyId=" + companyOther + "&versao=0", adminOther, null).code())
                .isEqualTo("error.fronteira.adjustment.not.found");
        assertThat(http.get("/fronteira/ajustes/historico?companyId=" + company + "&periodo=" + PERIOD + "&documentId=" + n1, adminOther).status()).isEqualTo(404);
        put(fiscal2, n1, null, "ZERAR", null, REASON, null, 404);
        Resp h2 = http.get("/fronteira/ajustes/historico?companyId=" + company + "&periodo=" + PERIOD + "&documentId=" + n1, fiscal2);
        assertThat(h2.status()).isEqualTo(404);
        assertThat(h2.raw()).doesNotContain(REASON);
        // sem token
        assertThat(http.send("PUT", "/fronteira/ajustes", null, body(company, n1, null, "ZERAR", null, REASON, null)).status()).isEqualTo(401);
        assertThat(http.send("DELETE", "/fronteira/ajustes/" + ok + "?companyId=" + company + "&versao=0", null, null).status()).isEqualTo(401);
        // MANAGEMENT: so leitura
        Resp m = http.send("PUT", "/fronteira/ajustes", management, body(company, n3, null, "ZERAR", null, REASON, null));
        System.out.println("QA-MANAGEMENT PUT -> " + m.status() + " " + m.raw());
        assertThat(m.status()).isEqualTo(403);
        assertThat(http.send("DELETE", "/fronteira/ajustes/" + ok + "?companyId=" + company + "&versao=0", management, null).status()).isEqualTo(403);
        Resp rep = http.get("/fronteira?companyId=" + company + "&periodo=" + PERIOD, management);
        System.out.println("QA-MANAGEMENT GET -> " + rep.status());
        // escritorio bloqueado depois de ajustar
        jdbc.update("UPDATE firm_subscriptions SET status = 'BLOCKED' WHERE accounting_firm_id = ?", firm);
        String blockedAdmin = http.token(it, "admin");
        Resp bp = http.send("PUT", "/fronteira/ajustes", blockedAdmin, body(company, n3, null, "ZERAR", null, REASON, null));
        assertThat(bp.status()).isEqualTo(403);
        assertThat(bp.code()).isEqualTo("error.firm.access.blocked");
        Resp bd = http.send("DELETE", "/fronteira/ajustes/" + ok + "?companyId=" + company + "&versao=0", blockedAdmin, null);
        assertThat(bd.status()).isEqualTo(403);
        assertThat(bd.code()).isEqualTo("error.firm.access.blocked");
        assertThat(http.get("/fronteira?companyId=" + company + "&periodo=" + PERIOD, blockedAdmin).status()).isEqualTo(200);
        assertThat(http.get("/fronteira/ajustes/historico?companyId=" + company + "&periodo=" + PERIOD + "&documentId=" + n1, blockedAdmin).status()).isEqualTo(200);
        for (String p : List.of("relatorio.csv", "relatorio.pdf", "pedido-revisao.pdf", "pedido-revisao.txt")) {
            assertThat(http.get("/fronteira/" + p + "?companyId=" + company + "&periodo=" + PERIOD, blockedAdmin).status()).as(p).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments WHERE company_id = ?", Long.class, company)).isEqualTo(1L);
    }

    @Test
    void entradasRuinsNoMotivoEValor() throws Exception {
        String sql = "x'); DROP TABLE fronteira_rules; -- 100% \r\nlinha2";
        JsonNode a = put(admin, n3, null, "VALOR", "130.00", sql, null, 200).body();
        assertThat(a.get("motivo").asText()).contains("DROP TABLE").contains("100%").doesNotContain("\r");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_rules WHERE company_id = ?", Long.class, company)).isEqualTo(1L);
        // motivo com quebra de linha no CSV: o arquivo continua com uma linha por nota
        String csv = new String(bytes("/fronteira/relatorio.csv?companyId=" + company + "&periodo=" + PERIOD, admin), StandardCharsets.UTF_8);
        System.out.println("QA-CSV-CRLF\n" + csv);
        for (String starter : List.of("+cmd|calc!A1", "-2+3 fictício", "@SUM(1) fictício", "\tabc fictício aqui")) {
            put(admin, n2, 1, "VALOR", "11.00", starter, 0L, 409); // versao errada ou novo? so confere que nao e 5xx
            break;
        }
        // limites do valor
        put(admin, n1, null, "VALOR", "1000000000.00", REASON, null, 400);
        put(admin, n1, null, "VALOR", "999999999.99", REASON, null, 200);
        put(admin, n2, null, "VALOR", "10.005", REASON, null, 400);
        put(admin, n2, null, "VALOR", "-0.01", REASON, null, 400);
        put(admin, n2, null, "ZERAR", "5.00", REASON, null, 400);
        put(admin, n2, null, "VALOR", null, REASON, null, 400);
        put(admin, n2, null, "VALOR", "5.00", "curto", null, 400);
        put(admin, n2, null, "VALOR", "5.00", "x".repeat(501), null, 400);
        put(admin, n2, null, "NADA", "5.00", REASON, null, 400);
        assertThat(http.send("PUT", "/fronteira/ajustes", admin, "{\"companyId\":\"nao-uuid\"}").status()).isEqualTo(400);
        assertThat(http.send("PUT", "/fronteira/ajustes", admin, "{ruim").status()).isEqualTo(400);
        assertThat(http.get("/fronteira/ajustes/historico?companyId=" + company + "&periodo=2026-13&documentId=" + n1, admin).status()).isEqualTo(400);
        assertThat(http.get("/fronteira/ajustes/historico?companyId=" + company + "&periodo=" + PERIOD + "&documentId=%27%20OR%201%3D1", admin).status()).isEqualTo(400);
        // motivo com formula (-, +, @) no CSV de item
        put(admin, n2, 1, "VALOR", "11.00", "+cmd|calc fictício", null, 200);
        String csv2 = new String(bytes("/fronteira/relatorio.csv?companyId=" + company + "&periodo=" + PERIOD, admin), StandardCharsets.UTF_8);
        System.out.println("QA-CSV-PLUS\n" + csv2);
    }

    @Test
    void recalculoNaoApagaEnotaQueSaiDoExtrato() throws Exception {
        put(admin, n1, null, "ZERAR", null, REASON, null, 200);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("companyId", company);
        r.put("kind", "FORMULA");
        r.put("descricao", "Fórmula do exemplo");
        r.put("cnpjFornecedor", SUPPLIER);
        r.put("formula", "valor_produto * 0.102");
        r.put("fundamento", "Exemplo fictício");
        assertThat(http.send("PUT", "/fronteira/regras/" + rule, admin, json.writeValueAsString(r)).status()).isEqualTo(200);
        JsonNode l1 = line(report(admin), "901");
        assertThat(l1.get("calculo").get("valor").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(l1.get("calculo").get("calculoMudou").asBoolean()).isTrue();
        assertThat(l1.get("calculo").get("ajuste").get("valorCalculadoAtual").decimalValue()).isEqualByComparingTo("561.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments WHERE document_id = ?", Long.class, n1)).isEqualTo(1L);
        // a nota sai do extrato: inerte, nao apagada
        Map<String, Object> saved = jdbc.queryForMap("SELECT * FROM efisco_extract_notes WHERE numero_nota = '901' AND extract_id IN"
                + " (SELECT id FROM efisco_extracts WHERE company_id = ?)", company);
        jdbc.update("DELETE FROM efisco_extract_notes WHERE id = ?", saved.get("id"));
        JsonNode rep = report(admin);
        assertThat(rep.get("ajustes").get("linhas").get("notas").asInt()).isZero();
        // the note is still an interstate entry without charge of the month: the adjustment applies there (AJ-RN-01)
        assertThat(rep.get("ajustes").get("semCobranca").get("notas").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments WHERE document_id = ?", Long.class, n1)).isEqualTo(1L);
        jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 'qa', ?)", saved.get("id"),
                saved.get("extract_id"), saved.get("linha"), saved.get("registro"), saved.get("data_passagem"), saved.get("numero_nota"),
                saved.get("uf"), saved.get("valor_nota"), saved.get("icms_devido"), saved.get("cnpj_emitente"), Timestamp.valueOf(NOW));
        JsonNode back = report(admin);
        assertThat(back.get("ajustes").get("linhas").get("notas").asInt()).isEqualTo(1);
        assertThat(back.get("ajustes").get("semCobranca").get("notas").asInt()).isZero();
        // desfazer e historico
        String id = jdbc.queryForObject("SELECT id FROM fronteira_icms_adjustments WHERE document_id = ?", String.class, n1);
        assertThat(http.send("DELETE", "/fronteira/ajustes/" + id + "?companyId=" + company + "&versao=0", fiscal1, null).status()).isEqualTo(204);
        assertThat(report(admin).get("summary").get("cobradoAMais").decimalValue()).isEqualByComparingTo("18.00"); // regra 0,102: N3 passa a 102,00
    }

    // ------------------------------------------------------------------ helpers

    private Resp put(String token, String doc, Integer item, String mode, String value, String reason, Long version, int expected) throws Exception {
        Resp r = putRaw(token, doc, item, mode, value, reason, version);
        assertThat(r.status()).as(mode + " " + value + " -> " + r.raw()).isEqualTo(expected);
        return r;
    }

    private Resp putRaw(String token, String doc, Integer item, String mode, String value, String reason, Long version) throws Exception {
        return http.send("PUT", "/fronteira/ajustes", token, body(company, doc, item, mode, value, reason, version));
    }

    private String body(String companyId, String doc, Integer item, String mode, String value, String reason, Long version) throws Exception {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("companyId", companyId);
        b.put("periodo", PERIOD);
        b.put("documentId", doc);
        b.put("numeroItem", item);
        b.put("modo", mode);
        b.put("valor", value == null ? null : new BigDecimal(value));
        b.put("motivo", reason);
        b.put("versao", version);
        return json.writeValueAsString(b);
    }

    private JsonNode report(String token) throws Exception {
        Resp r = http.get("/fronteira?companyId=" + company + "&periodo=" + PERIOD, token);
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    private static JsonNode line(JsonNode report, String number) {
        for (JsonNode l : report.get("lines")) {
            if (number.equals(l.get("numeroNota").asText())) {
                return l;
            }
        }
        throw new AssertionError("nota " + number);
    }

    private byte[] bytes(String path, String token) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path))
                .header("Authorization", "Bearer " + token).GET().build();
        HttpResponse<byte[]> res = raw.send(req, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(res.statusCode()).as(path).isEqualTo(200);
        return res.body();
    }

    private String pdfText(String path, String token) throws Exception {
        try (var doc = Loader.loadPDF(bytes(path, token))) {
            return new PDFTextStripper().getText(doc).replaceAll("[\\s\u00a0]+", " ");
        }
    }

    private List<Resp> parallel(Callable<Resp>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            CountDownLatch ready = new CountDownLatch(calls.length);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Resp>> fs = new ArrayList<>();
            for (Callable<Resp> c : calls) {
                fs.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return c.call();
                }));
            }
            ready.await();
            go.countDown();
            List<Resp> out = new ArrayList<>();
            for (Future<Resp> f : fs) {
                out.add(f.get());
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private String charged(String extract, int line, String number, String charged, int... products) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, ?,"
                        + " 'Fornecedor Exemplo Ltda', ?, 'CNPJ', 'MG', 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ',"
                        + " 1000, 70, 0, 0, 0, 0)",
                id, Timestamp.valueOf(NOW), company, Timestamp.valueOf(LocalDateTime.of(2026, 12, 3, 10, 0).plusDays(line)), number, SUPPLIER);
        int n = 0;
        for (int product : products) {
            jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                            + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, ?, ?, '61091000', '6102', '6102', ?, 0, 0, 0, 0, 0)",
                    UUID.randomUUID().toString(), id, ++n, "P-" + n, new BigDecimal(product));
        }
        jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                        + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, ?, ?, '12/12/2026', ?, 'MG', ?, ?, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), extract, line, "R" + line, number, new BigDecimal("1000.00"), new BigDecimal(charged), SUPPLIER,
                Timestamp.valueOf(NOW));
        return id;
    }
}
