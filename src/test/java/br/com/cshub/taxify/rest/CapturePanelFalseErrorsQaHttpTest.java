package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA dos falsos erros do painel da captura (spec 2026-11-30) por HTTP real: PF com CPF = nao se aplica, documento ausente ou
 * invalido e UF ausente = cadastro incompleto, falha transitoria do SIEG pela volta real da fila; consistencia entre lista,
 * detalhe, summary.byStatus, filtro situacao= e tipo=; plataforma sem CNPJ; com as chaves de completude ligadas e desligadas.
 * {@code qa.keep=true} nao apaga a massa (para o front). So roda com DB_HOST=localhost. Dados ficticios.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=qafe.csadmin",
        "taxify.platform.firm-id=" + CapturePanelFalseErrorsQaHttpTest.PLATFORM_FIRM,
        "taxify.capture-panel.platform-enabled=true",
        "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-", "fiscal-xml.sync.reference-date=2026-11-30"
})
class CapturePanelFalseErrorsQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000c0dea";
    private static final String BASE = "http://localhost:%d/taxify-service/api/v1";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final String PREFIX = "qafe.";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 30, 10, 0);
    private static final boolean KEEP = Boolean.getBoolean("qa.keep");
    private static final String CPF_TEXT = "Este canal exige CNPJ e a empresa não tem (pessoa física): não se aplica";
    private static final String CNPJ_TEXT = "Falta o CNPJ no cadastro da empresa";
    private static final String UF_TEXT = "Falta a UF no cadastro da empresa";

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaFeClock() {
            return new MutableClock(NOW);
        }
    }

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MutableClock clock;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private CapturePanelProperties panel;
    @Autowired
    private SefazCteProperties cte;

    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<String, String> ids = new TreeMap<>();
    private String firmA;
    private String firmB;

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        System.out.println("QA-JDBC " + connection);
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        clock.set(NOW);
        firmA = fixed("firm-a");
        firmB = fixed("firm-b");
        for (String f : List.of(firmA, firmB, PLATFORM_FIRM)) {
            removeFirm(f);
        }
    }

    @AfterEach
    void tearDown() {
        cte.setEnabled(false);
        if (!KEEP) {
            for (String f : List.of(firmA, firmB, PLATFORM_FIRM)) {
                removeFirm(f);
            }
        }
    }

    @Test
    void falseErrorsOverRealHttp() throws Exception {
        seed();
        String admin = token("admin.a");
        String fiscal = token("fiscal.a");
        String csadmin = token("csadmin");

        for (boolean completeness : new boolean[]{false, true}) {
            panel.setCompletenessEnabled(completeness);
            panel.setCompletenessCountersEnabled(completeness);
            for (boolean cteOn : new boolean[]{false, true}) {
                cte.setEnabled(cteOn);
                String tag = "completude=" + completeness + " cte=" + cteOn;
                JsonNode view = ok("/capture-panel?size=100", admin);

                // ---- PF (CPF): nao se aplica, nao e erro
                for (String key : List.of("pf", "pf-masked", "pf-nouf")) {
                    JsonNode r = row(view, key);
                    for (String ch : List.of("SEFAZ", "ADN")) {
                        assertThat(r.at("/channels/" + ch + "/status").asText()).as(tag + key + ch).isEqualTo("NOT_APPLICABLE");
                        assertThat(r.at("/channels/" + ch + "/reason").asText()).as(tag + key + ch).isEqualTo(CPF_TEXT);
                        assertThat(r.at("/channels/" + ch + "/failureCode").isMissingNode() || r.at("/channels/" + ch + "/failureCode").isNull()).isTrue();
                    }
                    if (cteOn) {
                        assertThat(r.at("/channels/SEFAZ_CTE/status").asText()).as(tag + key + "cte").isEqualTo("NOT_APPLICABLE");
                    }
                    assertThat(r.get("status").asText()).as(tag + key).isEqualTo("EM_DIA");
                    assertThat(r.get("statusReason").asText()).doesNotContain("CNPJ");
                }
                // ---- PJ sem documento / documento invalido: cadastro incompleto (o texto do CNPJ)
                for (String key : List.of("nodoc", "invalid", "short12", "nouf-nodoc")) {
                    JsonNode r = row(view, key);
                    for (String ch : List.of("SEFAZ", "ADN")) {
                        assertThat(r.at("/channels/" + ch + "/status").asText()).as(tag + key + ch).isEqualTo("INCOMPLETE_REGISTRATION");
                        assertThat(r.at("/channels/" + ch + "/reason").asText()).as(tag + key + ch).isEqualTo(CNPJ_TEXT);
                    }
                    if (cteOn) {
                        assertThat(r.at("/channels/SEFAZ_CTE/status").asText()).as(tag + key + "cte").isEqualTo("INCOMPLETE_REGISTRATION");
                        assertThat(r.at("/channels/SEFAZ_CTE/reason").asText()).isEqualTo(CNPJ_TEXT);
                    }
                    assertThat(r.get("status").asText()).as(tag + key).isEqualTo("INCOMPLETE_REGISTRATION");
                    assertThat(r.get("statusReason").asText()).isEqualTo(CNPJ_TEXT);
                }
                // ---- sem UF: SEFAZ e CT-e incompletos; ADN nao depende de UF
                JsonNode nouf = row(view, "nouf");
                assertThat(nouf.at("/channels/SEFAZ/status").asText()).isEqualTo("INCOMPLETE_REGISTRATION");
                assertThat(nouf.at("/channels/SEFAZ/reason").asText()).isEqualTo(UF_TEXT);
                assertThat(nouf.at("/channels/ADN/status").asText()).isEqualTo("NOT_CONFIGURED");
                if (cteOn) {
                    assertThat(nouf.at("/channels/SEFAZ_CTE/status").asText()).isEqualTo("INCOMPLETE_REGISTRATION");
                    assertThat(nouf.at("/channels/SEFAZ_CTE/reason").asText()).isEqualTo(UF_TEXT);
                }
                assertThat(nouf.get("status").asText()).as("pesa como PENDENTE (ADN nao configurado = NOT_CONFIGURED nao pesa)")
                        .isEqualTo("INCOMPLETE_REGISTRATION");
                // CNPJ precede UF (sem UF e sem CNPJ -> texto do CNPJ), ja conferido em nouf-nodoc acima
                // ---- empresa normal continua EM_DIA / NOT_CONFIGURED (sem regressao)
                assertThat(row(view, "ok").get("status").asText()).isIn("EM_DIA");

                // ---- SIEG: falhas transitorias pela volta real da fila (firma A: fila curta, ~30 min)
                assertSieg(view, "r-recent", "ATRASADA", null);
                assertSieg(view, "r-20h", "ATRASADA", null);
                assertSieg(view, "r-40h-short", "COM_ERRO", "SIEG_RATE_LIMITED");
                assertSieg(view, "r-3fail", "COM_ERRO", "SIEG_RATE_LIMITED");
                assertSieg(view, "r-unavail", "ATRASADA", null);
                assertSieg(view, "r-unavail-old", "COM_ERRO", "SIEG_UNAVAILABLE");
                assertSieg(view, "r-auth", "COM_ERRO", "SIEG_AUTH");
                assertSieg(view, "r-24h-edge", "ATRASADA", null);
                assertSieg(view, "r-24h-over", "COM_ERRO", "SIEG_RATE_LIMITED");

                // ---- consistencia: lista x detalhe x summary x filtro
                Map<String, Integer> byStatus = new TreeMap<>();
                for (JsonNode r : view.at("/page/content")) {
                    byStatus.merge(r.get("status").asText(), 1, Integer::sum);
                    JsonNode d = ok("/capture-panel/companies/" + r.get("companyId").asText(), admin);
                    assertThat(d.get("status").asText()).as(tag + " detalhe " + r.get("companyName")).isEqualTo(r.get("status").asText());
                    assertThat(d.path("statusReason").asText("")).isEqualTo(r.path("statusReason").asText(""));
                    for (String ch : List.of("SIEG", "SEFAZ", "ADN")) {
                        assertThat(d.at("/channels/" + ch + "/status").asText()).as(tag + " detalhe " + ch)
                                .isEqualTo(r.at("/channels/" + ch + "/status").asText());
                        assertThat(d.at("/channels/" + ch + "/reason").asText()).isEqualTo(r.at("/channels/" + ch + "/reason").asText());
                    }
                }
                long total = view.at("/page/totalElements").asLong();
                long sum = 0;
                for (Map.Entry<String, JsonNode> e : view.at("/summary/byStatus").properties()) {
                    long expected = byStatus.getOrDefault(e.getKey(), 0);
                    assertThat(e.getValue().asLong()).as(tag + " summary " + e.getKey()).isEqualTo(expected);
                    sum += e.getValue().asLong();
                }
                assertThat(sum).isEqualTo(total);
                // BUG-1 corrigido: PF so com SEFAZ/ADN no plano (sem SIEG) e NOT_APPLICABLE, nao FORA_DO_PLANO
                assertThat(row(view, "pf-nosieg").get("status").asText()).isEqualTo("NOT_APPLICABLE");
                assertThat(view.at("/summary/byStatus/NOT_APPLICABLE").asLong()).isEqualTo(1);
                assertThat(view.at("/summary/byStatus/INCOMPLETE_REGISTRATION").asLong()).isEqualTo(5);
                for (String s : List.of("NOT_APPLICABLE", "INCOMPLETE_REGISTRATION", "COM_ERRO", "ATRASADA", "PENDENTE", "EM_DIA")) {
                    JsonNode f = ok("/capture-panel?size=100&situacao=" + s, admin);
                    assertThat(f.at("/page/totalElements").asLong()).as(tag + " filtro " + s).isEqualTo((long) byStatus.getOrDefault(s, 0));
                    for (JsonNode r : f.at("/page/content")) {
                        assertThat(r.get("status").asText()).isEqualTo(s);
                    }
                    // o summary nao muda com o filtro (sobre toda a base)
                    assertThat(f.at("/summary/byStatus/" + s).asLong()).isEqualTo(view.at("/summary/byStatus/" + s).asLong());
                }
                // "precisa de atencao" (tipo=): PF / cadastro incompleto nunca entram so por isso
                for (String tipo : List.of("NFSE", "NFE_RECEBIDAS", "NFE_EMITIDAS", "EVENTOS")) {
                    List<String> in = idsOf(ok("/capture-panel?size=100&tipo=" + tipo, admin));
                    for (String key : List.of("pf", "pf-masked", "pf-nouf", "nodoc", "invalid", "short12", "nouf", "nouf-nodoc")) {
                        assertThat(in).as(tag + " tipo=" + tipo + " " + key).doesNotContain(ids.get(key));
                    }
                }
                assertThat(call("GET", "/capture-panel?situacao=NOT_APPLICABLE&situacao=INCOMPLETE_REGISTRATION", admin).status()).isEqualTo(200);
                assertThat(call("GET", "/capture-panel?situacao=XYZ", admin).status()).isEqualTo(400);
                // o missingCertificate nao conta PF / incompleto
                JsonNode miss = ok("/capture-panel?size=100&missingCertificate=true", admin);
                for (String key : List.of("pf", "pf-masked", "pf-nouf", "nodoc", "invalid", "short12", "nouf-nodoc")) {
                    assertThat(idsOf(miss)).as(tag + " missingCertificate " + key).doesNotContain(ids.get(key));
                }

                // ---- completude / countedAt nao afetados
                if (completeness) {
                    assertThat(view.at("/summary/completeness").isMissingNode() || view.at("/summary/completeness").isNull()).isFalse();
                    assertThat(row(view, "pf").at("/completeness/status").asText()).isNotBlank();
                } else {
                    assertThat(view.at("/summary/completeness").isMissingNode() || view.at("/summary/completeness").isNull()).isTrue();
                }
                System.out.println("QA-FE " + tag + " byStatus=" + view.at("/summary/byStatus") + " countedAt="
                        + view.at("/summary/countedAt") + view.at("/page/content/0/countedAt"));
            }
        }
        cte.setEnabled(false);
        panel.setCompletenessEnabled(true);

        // ---- acesso: sem token 401; outro escritorio 404; FISCAL fora da carteira 404
        assertThat(call("GET", "/capture-panel", null).status()).isEqualTo(401);
                assertThat(call("GET", "/capture-panel/companies/" + ids.get("pf"), fiscal).status()).isEqualTo(404);
        assertThat(idsOf(ok("/capture-panel?size=100", fiscal))).containsExactly(ids.get("ok"));

        // ---- plataforma: mesmos estados, nunca CNPJ/CPF
        Resp platform = call("GET", "/platform/capture-panel?size=100&situacao=NOT_APPLICABLE&situacao=INCOMPLETE_REGISTRATION", csadmin);
        assertThat(platform.status()).isEqualTo(200);
        JsonNode pv = json.readTree(platform.raw());
        // 5 INCOMPLETE_REGISTRATION + 1 NOT_APPLICABLE (PF sem SIEG no plano, BUG-1 corrigido)
        assertThat(pv.at("/page/totalElements").asLong()).isEqualTo(6);
        List<String> numbers = jdbc.queryForList("SELECT d.number FROM documents d JOIN companies c ON c.document_id = d.id"
                + " WHERE c.accounting_firm_id IN (?, ?) AND d.number <> ''", String.class, firmA, firmB);
        for (String n : numbers) {
            assertThat(platform.raw()).doesNotContain(n).doesNotContain(n.replaceAll("\\D", "").substring(0, Math.min(8, n.replaceAll("\\D", "").length())) + "/");
        }
        for (JsonNode r : pv.at("/page/content")) {
            Resp d = call("GET", "/platform/capture-panel/companies/" + r.get("companyId").asText(), csadmin);
            assertThat(d.status()).isEqualTo(200);
            for (String n : numbers) {
                assertThat(d.raw()).doesNotContain(n);
            }
        }
    }

    @Test
    void longQueueStretchesTheTransientWindow() throws Exception {
        seedB();
        String adminB = token("admin.b");
        JsonNode b = ok("/capture-panel?size=100", adminB);
        assertSieg(b, "b-40h", "ATRASADA", null);
        assertSieg(b, "b-100h", "ATRASADA", null);
        assertSieg(b, "b-110h", "COM_ERRO", "SIEG_RATE_LIMITED");
        assertSieg(b, "b-3fail-long", "COM_ERRO", "SIEG_RATE_LIMITED");
        assertSieg(b, "b-auth-long", "COM_ERRO", "SIEG_AUTH");
        // fronteira: a fila encurta (a tentada ha 35 h e tentada agora) -> a mesma b-40h vira COM_ERRO
        jdbc.update("UPDATE fiscal_xml_sync_control SET last_attempt_at = ? WHERE company_id = ?", Timestamp.valueOf(NOW.minusMinutes(5)), ids.get("b-slow"));
        JsonNode shortLap = ok("/capture-panel?size=100", adminB);
        assertSieg(shortLap, "b-40h", "COM_ERRO", "SIEG_RATE_LIMITED");
        assertSieg(shortLap, "b-100h", "COM_ERRO", "SIEG_RATE_LIMITED");
        // o escritorio de outro dono nao enxerga a empresa de A (404) - cruzamento
        assertThat(call("GET", "/capture-panel/companies/" + fixed("pf"), adminB).status()).isEqualTo(404);
    }

    private void assertSieg(JsonNode view, String key, String status, String code) {
        JsonNode r = row(view, key);
        String s = r.at("/channels/SIEG/status").asText();
        assertThat(s).as(key + " " + r.at("/channels/SIEG")).isEqualTo(status);
        System.out.println("QA-SIEG " + key + " status=" + s + " lastFailure=" + r.at("/lastFailure/code") + " reason=" + r.at("/channels/SIEG/reason"));
        if (code == null) {
            assertThat(r.at("/channels/SIEG/reason").asText()).as(key + " aviso de espera, nao erro").contains("tenta de novo");
        } else {
            assertThat(r.at("/lastFailure/code").asText()).as(key).isEqualTo(code);
        }
        assertThat(r.get("status").asText()).as(key + " empresa").isEqualTo(status);
    }

    // ============================================================================================ massa

    private void seed() {
        firm(firmA, "Escritorio Exemplo QA", "ACTIVE");
        firm(PLATFORM_FIRM, "CS Hub QA", null);
        String planA = plan(firmA);
        user(PLATFORM_FIRM, "csadmin", "ADMIN", null);
        user(firmA, "admin.a", "ADMIN", null);
        String fiscal = user(firmA, "fiscal.a", "EMPLOYEE", "FISCAL");

        List<String> upToDate = new ArrayList<>();
        // cadastro
        upToDate.add(co("pf", firmA, "Pessoa Fisica Exemplo", "52998224725", "PE", planA));
        upToDate.add(co("pf-masked", firmA, "Pessoa Fisica Mascarada", "529.982.247-25", "PE", planA));
        upToDate.add(co("pf-nouf", firmA, "Pessoa Fisica Sem UF", "11144477735", null, planA));
        upToDate.add(co("nodoc", firmA, "Sem Documento Ltda", "", "PE", planA));
        upToDate.add(co("invalid", firmA, "Documento Torto Ltda", "123456789", "PE", planA));
        upToDate.add(co("short12", firmA, "Doze Digitos Ltda", "123456789012", "PE", planA));
        upToDate.add(co("nouf", firmA, "Sem UF Ltda", cnpj("20000001", "0001"), null, planA));
        upToDate.add(co("nouf-nodoc", firmA, "Sem UF e Sem CNPJ Ltda", "", null, planA));
        // PF sem SIEG no plano (so SEFAZ e ADN): todos os canais "nao se aplica" -> a empresa toda e NOT_APPLICABLE
        String planNoSieg = fixed("plan-nosieg");
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano sem SIEG', ?)",
                planNoSieg, Timestamp.valueOf(NOW), firmA);
        for (PlanServiceEnum service : List.of(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION)) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", planNoSieg, service.name());
        }
        co("pf-nosieg", firmA, "Pessoa Fisica Sem SIEG", "52998224725", "PE", planNoSieg);
        String ok = co("ok", firmA, "Empresa Normal Ltda", cnpj("20000002", "0001"), "PE", planA);
        upToDate.add(ok);
        portfolio(fiscal, ok);
        // SIEG 429 etc. (firma A: todas tentadas ha 30 min => volta observada curta)
        String[] keys = {"r-recent", "r-20h", "r-40h-short", "r-3fail", "r-unavail", "r-unavail-old", "r-auth", "r-24h-edge", "r-24h-over"};
        int n = 3;
        for (String k : keys) {
            upToDate.add(co(k, firmA, "Limitada " + k + " Ltda", cnpj("2000" + String.format("%04d", n++), "0001"), "PE", planA));
        }
        siegControl(upToDate, 30);
        transientFailure("r-recent", "SIEG_RATE_LIMITED", "429", 1, 2);
        transientFailure("r-20h", "SIEG_RATE_LIMITED", "429", 2, 20);
        transientFailure("r-40h-short", "SIEG_RATE_LIMITED", "429", 1, 40);
        transientFailure("r-3fail", "SIEG_RATE_LIMITED", "429", 3, 1);
        transientFailure("r-unavail", "SIEG_UNAVAILABLE", "503", 1, 3);
        transientFailure("r-unavail-old", "SIEG_UNAVAILABLE", "503", 2, 30);
        transientFailure("r-auth", "SIEG_AUTH", "401", 1, 1);
        transientFailure("r-24h-edge", "SIEG_RATE_LIMITED", "429", 1, 24);
        transientFailure("r-24h-over", "SIEG_RATE_LIMITED", "429", 1, 25);

    }

    private void seedB() {
        firm(firmB, "Escritorio Beta QA", "ACTIVE");
        firm(PLATFORM_FIRM, "CS Hub QA", null);
        String planB = plan(firmB);
        user(PLATFORM_FIRM, "csadmin", "ADMIN", null);
        user(firmB, "admin.b", "ADMIN", null);
        // fila longa (global): uma empresa tentada ha 35 h = volta observada de 35 h => janela de 105 h
        List<String> bAll = new ArrayList<>();
        String[] bkeys = {"b-40h", "b-100h", "b-110h", "b-3fail-long", "b-auth-long"};
        int m = 20;
        for (String k : bkeys) {
            bAll.add(co(k, firmB, "Fila Longa " + k + " Ltda", cnpj("3000" + String.format("%04d", m++), "0001"), "PE", planB));
        }
        String slow = co("b-slow", firmB, "Tentada Ha 35h Ltda", cnpj("30000099", "0001"), "PE", planB);
        bAll.add(slow);
        siegControl(bAll, 30);
        jdbc.update("UPDATE fiscal_xml_sync_control SET last_attempt_at = ? WHERE company_id = ?", Timestamp.valueOf(NOW.minusHours(35)), slow);
        transientFailure("b-40h", "SIEG_RATE_LIMITED", "429", 1, 40);
        transientFailure("b-100h", "SIEG_RATE_LIMITED", "429", 1, 100);
        transientFailure("b-110h", "SIEG_RATE_LIMITED", "429", 1, 110);
        transientFailure("b-3fail-long", "SIEG_RATE_LIMITED", "429", 3, 40);
        transientFailure("b-auth-long", "SIEG_AUTH", "401", 1, 40);
    }

    private String co(String key, String firm, String name, String number, String uf, String plan) {
        String id = fixed(key);
        ids.put(key, id);
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        String type = number.replaceAll("\\D", "").length() == 11 ? "CPF" : "CNPJ";
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, ?)", document, now, number, type);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, ?)", id, now, firm, document, name, uf);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                Date.valueOf(LocalDate.of(2026, 1, 1)), Date.valueOf(LocalDate.of(2027, 12, 31)), id, plan);
        return id;
    }

    private void siegControl(List<String> companies, int attemptMinutesAgo) {
        Timestamp now = Timestamp.valueOf(NOW);
        Timestamp attempt = Timestamp.valueOf(NOW.minusMinutes(attemptMinutesAgo));
        Timestamp checked = Timestamp.valueOf(NOW.minusHours(1));
        Date today = Date.valueOf(NOW.toLocalDate());
        for (String company : companies) {
            jdbc.update("INSERT INTO fiscal_xml_sync_control (id, company_id, deleted, created_by, created_date, last_attempt_at,"
                    + " received_events_checked_on, issued_events_checked_on, service_invoices_checked_on)"
                    + " VALUES (?, ?, 0, 'qa', ?, ?, ?, ?, ?)", UUID.randomUUID().toString(), company, now, attempt, today, today, today);
            for (String side : List.of("RECEIVED", "ISSUED")) {
                jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                        + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by, created_date,"
                        + " deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-11', '2026-11-01', '2026-11-29', 0, ?, 0, ?, 'qa', ?, 0)",
                        UUID.randomUUID().toString(), company, side, checked, checked, now);
            }
        }
    }

    private void transientFailure(String key, String code, String providerStatus, int failures, int successHoursAgo) {
        Timestamp failedAt = Timestamp.valueOf(NOW.minusMinutes(40));
        jdbc.update("INSERT INTO capture_stage_status (id, company_id, stage, last_outcome, last_outcome_at, last_failure_at,"
                + " last_success_at, failure_code, provider_status, consecutive_failures, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'SIEG_RECEIVED', 'FAILURE', ?, ?, ?, ?, ?, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), ids.get(key), failedAt, failedAt, Timestamp.valueOf(NOW.minusHours(successHoursAgo)),
                code, providerStatus, failures, Timestamp.valueOf(NOW));
    }

    private String fixed(String name) {
        return UUID.nameUUIDFromBytes(("qafe:" + name).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void firm(String id, String name, String status) {
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now, name);
        if (status != null) {
            jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                    + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, status, now);
        }
    }

    private String plan(String firm) {
        String id = fixed("plan-" + firm);
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano Teste', ?)",
                id, Timestamp.valueOf(NOW), firm);
        for (PlanServiceEnum service : List.of(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION)) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = fixed("user-" + login);
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')", document, now,
                String.format("%011d", Math.abs(login.hashCode()) % 100000000000L));
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, PREFIX + login, "Pessoa " + login + " Ficticia", login + "@exemplo.test",
                passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void portfolio(String user, String company) {
        jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by) VALUES (?, ?, 'MEMBER', 0, ?, 'qa')",
                user, company, Timestamp.valueOf(NOW));
    }

    private void removeFirm(String firm) {
        for (String company : jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm)) {
            for (String table : List.of("fiscal_xml_sync_control", "sefaz_dist_control", "nfse_adn_control", "company_certificates",
                    "fiscal_document_sources", "fiscal_documents", "fiscal_document_day_counts", "capture_count_stale",
                    "capture_period_counts", "subscriptions", "users_companies", "capture_stage_status")) {
                jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", company);
            }
        }
        jdbc.update("DELETE FROM capture_read_failures WHERE stream_id IN (SELECT id FROM capture_stream WHERE scope_id = ?)", firm);
        jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        for (String p : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", p);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", p);
        }
        jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firm);
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> user : users) {
            for (String table : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings",
                    "password_reset_tokens", "user_access_profiles", "users_companies")) {
                jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", user.get("id"));
            }
        }
        List<String> docs = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        docs.forEach(d -> jdbc.update("DELETE FROM documents WHERE id = ?", d));
        users.forEach(u -> jdbc.update("DELETE FROM documents WHERE id = ?", u.get("document_id")));
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    static String cnpj(String root, String establishment) {
        String base = root + establishment;
        int d1 = check(base, new int[]{5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        int d2 = check(base + d1, new int[]{6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        return base + d1 + d2;
    }

    private static int check(String digits, int[] weights) {
        int sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += (digits.charAt(i) - '0') * weights[i];
        }
        int rest = sum % 11;
        return rest < 2 ? 0 : 11 - rest;
    }

    // ============================================================================================ HTTP

    record Resp(int status, String raw) {
    }

    private Resp call(String method, String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(String.format(BASE, port) + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> r = http.send(b.method(method, HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(r.statusCode(), r.body());
    }

    private JsonNode ok(String path, String token) throws Exception {
        Resp r = call("GET", path, token);
        assertThat(r.status()).as(path + " -> " + r.raw()).isEqualTo(200);
        return json.readTree(r.raw());
    }

    private String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((PREFIX + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(String.format(BASE, port) + "/auth"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    private List<String> idsOf(JsonNode view) {
        List<String> out = new ArrayList<>();
        view.at("/page/content").forEach(r -> out.add(r.get("companyId").asText()));
        return out;
    }

    private JsonNode row(JsonNode view, String key) {
        String id = ids.get(key);
        for (JsonNode r : view.at("/page/content")) {
            if (r.get("companyId").asText().equals(id)) {
                return r;
            }
        }
        throw new AssertionError(key + " fora da pagina");
    }
}
