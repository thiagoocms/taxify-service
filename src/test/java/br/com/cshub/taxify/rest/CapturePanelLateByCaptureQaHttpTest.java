package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA da spec 2026-12-02 (Atrasada sem falso positivo) por HTTP real: CA-ATR-01 a 13, CT-01 a 18 sobre uma massa ficticia de
 * varios escritorios (cada um com a saude do NSU de um cenario). Roda tambem no master (a chave nova e ligada por reflexao e os
 * campos novos sao lidos como JsonNode), para comparar a resposta com a chave desligada: {@code -Dqa.dumpDir=...}.
 * {@code -Dqa.perf=true} mede o numero de consultas (Com_select) e p50/p95. So roda com DB_HOST=localhost. Dados ficticios.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=qaatr.csadmin",
        "taxify.platform.firm-id=" + CapturePanelLateByCaptureQaHttpTest.PLATFORM_FIRM,
        "taxify.capture-panel.platform-enabled=true",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-",
        "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-", "fiscal-xml.sync.reference-date=2026-12-01"
})
class CapturePanelLateByCaptureQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000a7b02";
    private static final String BASE = "http://localhost:%d/taxify-service/api/v1";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final String PREFIX = "qaatr.";
    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0);
    private static final boolean KEEP = Boolean.getBoolean("qa.keep");

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaAtrClock() {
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
    private SiegNsuProperties nsuProperties;
    @Autowired
    private FiscalXmlSyncProperties syncProperties;
    @Autowired
    private FirmCaptureProviderRepository providerRepository;
    @Autowired
    private CaptureStreamRepository streamRepository;

    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<String, String> firms = new LinkedHashMap<>();
    private final Map<String, String> streams = new LinkedHashMap<>();
    private final Map<String, String> companies = new LinkedHashMap<>();
    private final List<String> cnpjs = new ArrayList<>();
    private final List<String> companyNames = new ArrayList<>();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        System.out.println("QA-JDBC " + connection);
        clock.set(NOW);
        panel.setPlatformEnabled(true);
        syncProperties.setEnabled(true);
        syncProperties.setCron("0 0/5 * * * *");
        syncProperties.setBatchSize(2);
        logs.list.clear();
        logs.start();
        root.addAppender(logs);
        cleanAll();
    }

    @AfterEach
    void tearDown() {
        root.detachAppender(logs);
        setKey(false);
        panel.setCompletenessEnabled(false);
        nsuProperties.setSentinelCountEnabled(false);
        syncProperties.setBatchSize(2);
        // sigilo: nenhum log com CNPJ, nome de empresa, e-mail, senha
        for (ILoggingEvent event : logs.list) {
            String m = event.getFormattedMessage();
            assertThat(m).as("log com dado sensivel").doesNotContain("@exemplo.test").doesNotContain(PASSWORD);
            for (String c : cnpjs) {
                assertThat(m).as("log com CNPJ").doesNotContain(c);
            }
            for (String n : companyNames) {
                assertThat(m).as("log com nome de empresa").doesNotContain(n);
            }
        }
        if (!KEEP) {
            cleanAll();
        }
    }

    private void setKey(boolean on) {
        try {
            panel.getClass().getMethod("setLateByCaptureEnabled", boolean.class).invoke(panel, on);
        } catch (NoSuchMethodException e) {
            assertThat(on).as("master nao tem a chave").isFalse();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void lateByCaptureOverRealHttp() throws Exception {
        Assumptions.assumeFalse(Boolean.getBoolean("qa.perf") || Boolean.getBoolean("qa.serve"));
        seed();
        String dump = System.getProperty("qa.dumpDir");

        // ============================================================ chave desligada: igual ao master
        setKey(false);
        if (dump != null) {
            Files.createDirectories(Path.of(dump));
            for (String k : firms.keySet()) {
                if (k.equals("platform")) {
                    continue;
                }
                Files.writeString(Path.of(dump, "list-" + k + ".json"), normalize(ok("/capture-panel?size=100", token("admin." + k))));
            }
            Files.writeString(Path.of(dump, "platform.json"), normalize(ok("/platform/capture-panel?size=100&firmId=" + firms.get("period"), token("csadmin"))));
            Files.writeString(Path.of(dump, "detail-c27.json"), normalize(ok("/capture-panel/companies/" + companies.get("ok-c27"), token("admin.ok"))));
            if (!hasKey()) {
                return; // master: so o dump
            }
        }
        JsonNode offOk = ok("/capture-panel?size=100", token("admin.ok"));
        assertThat(nul(row(offOk, "ok-c27").at("/channels/SIEG/freshness"))).isTrue();
        assertThat(nul(offOk.at("/queue/slow"))).isTrue();
        assertThat(row(offOk, "ok-c27").get("status").asText()).as("CT-18").isEqualTo("ATRASADA");
        assertThat(row(offOk, "ok-c27").get("statusReason").asText()).isEqualTo("Sem verificação completa há 27 h");
        assertThat(row(ok("/capture-panel?size=100", token("admin.stale150")), "stale150-c1").get("status").asText()).isEqualTo("EM_DIA");

        // ============================================================ chave ligada
        setKey(true);
        // CA-ATR-01 / CT-01 / CT-03 / CT-05
        JsonNode on = ok("/capture-panel?size=100", token("admin.ok"));
        JsonNode c27 = row(on, "ok-c27");
        assertThat(c27.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(c27.at("/channels/SIEG/freshness/basis").asText()).isEqualTo("NSU");
        assertThat(c27.at("/channels/SIEG/freshness/limitHours").asInt()).isEqualTo(48);
        assertThat(c27.at("/channels/SIEG/freshness/countedAgoHours").asInt()).isEqualTo(27);
        assertThat(c27.at("/channels/SIEG/freshness/info").asText()).isEqualTo("Total do SIEG conferido há 27 h; as notas entram pelo NSU");
        assertThat(row(on, "ok-c48").get("status").asText()).as("CT-03 48 h exatas").isEqualTo("EM_DIA");
        JsonNode c48p = row(on, "ok-c48p");
        assertThat(c48p.get("status").asText()).as("CT-03 48 h 01 min").isEqualTo("ATRASADA");
        assertThat(c48p.get("statusReason").asText()).isEqualTo("Total do SIEG não conferido há 48 h: a falta de notas não está sendo comparada");
        JsonNode never = row(on, "ok-never");
        assertThat(never.get("status").asText()).isEqualTo("ATRASADA");
        assertThat(never.get("statusReason").asText()).isEqualTo("Total do SIEG ainda não conferido: a falta de notas não está sendo comparada");
        // detalhe tem o mesmo freshness
        JsonNode detail = ok("/capture-panel/companies/" + companies.get("ok-c27"), token("admin.ok"));
        assertThat(detail.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(detail.at("/channels/SIEG/freshness/info").asText()).isEqualTo("Total do SIEG conferido há 27 h; as notas entram pelo NSU");
        // CA-ATR-10: filtro tipo
        List<String> recv = ids(ok("/capture-panel?size=100&tipo=NFE_RECEBIDAS", token("admin.ok")));
        assertThat(recv).doesNotContain(companies.get("ok-c27"), companies.get("ok-c48")).contains(companies.get("ok-c48p"), companies.get("ok-never"));
        assertThat(ids(ok("/capture-panel?size=100&situacao=ATRASADA", token("admin.ok"))))
                .containsExactlyInAnyOrder(companies.get("ok-c48p"), companies.get("ok-never"));
        assertThat(ids(ok("/capture-panel?size=100&situacao=EM_DIA", token("admin.ok"))))
                .containsExactlyInAnyOrder(companies.get("ok-c27"), companies.get("ok-c48"));

        // CA-ATR-02 / CT-02 / CT-14: parado 150 min; todas as empresas; hora de Recife; fronteira 120/121
        JsonNode stale = ok("/capture-panel?size=100", token("admin.stale150"));
        for (String k : List.of("stale150-c1", "stale150-c2")) {
            assertThat(row(stale, k).get("status").asText()).isEqualTo("ATRASADA");
            assertThat(row(stale, k).get("statusReason").asText()).isEqualTo("Captura pelo NSU parada: em dia pela última vez em 02/12 07:30 (escritório)");
            assertThat(row(stale, k).at("/channels/SIEG/status").asText()).isEqualTo("ATRASADA");
        }
        assertThat(ids(ok("/capture-panel?size=100&tipo=NFE_RECEBIDAS", token("admin.stale150")))).hasSize(2);
        assertThat(ids(ok("/capture-panel?size=100&situacao=ATRASADA", token("admin.stale150")))).hasSize(2);
        assertThat(row(ok("/capture-panel?size=100", token("admin.s120")), "s120-c1").get("status").asText()).as("CT-02 120 min").isEqualTo("EM_DIA");
        assertThat(row(ok("/capture-panel?size=100", token("admin.s121")), "s121-c1").get("status").asText()).as("CT-02 121 min").isEqualTo("ATRASADA");
        assertThat(row(ok("/capture-panel?size=100", token("admin.s45")), "s45-c1").get("status").asText()).as("CA-ATR-04 STALE 45 min").isEqualTo("EM_DIA");
        // ... e o bloco nsu / faixa continuam
        assertThat(row(stale, "stale150-c1").at("/channels/SIEG/nsu/health").asText()).isEqualTo("CRITICAL");

        // CA-ATR-03 / CT-10: credencial recusada (vem antes do STALE_CRITICAL) e 6 falhas; 5 falhas nao mudam
        JsonNode cred = row(ok("/capture-panel?size=100", token("admin.cred")), "cred-c1");
        assertThat(cred.get("status").asText()).isEqualTo("COM_ERRO");
        assertThat(cred.get("statusReason").asText()).isEqualTo("Captura pelo NSU sem chave válida do SIEG (escritório)");
        assertThat(nul(cred.get("failureCode"))).as("failureCode nulo").isTrue();
        JsonNode f6 = row(ok("/capture-panel?size=100", token("admin.fail6")), "fail6-c1");
        assertThat(f6.get("status").asText()).isEqualTo("COM_ERRO");
        assertThat(f6.get("statusReason").asText()).isEqualTo("Captura pelo NSU falhando: 6 tentativas seguidas sem sucesso (escritório)");
        assertThat(nul(f6.get("failureCode"))).isTrue();
        assertThat(row(ok("/capture-panel?size=100", token("admin.fail5")), "fail5-c1").get("status").asText()).isEqualTo("EM_DIA");
        assertThat(ids(ok("/capture-panel?size=100&situacao=COM_ERRO", token("admin.fail6")))).containsExactly(companies.get("fail6-c1"));

        // CA-ATR-05 / CT-09: lacuna nao e atraso, completude NOT_GUARANTEED; lacuna + parado = ATRASADA
        panel.setCompletenessEnabled(true);
        JsonNode gap = row(ok("/capture-panel?size=100", token("admin.gap")), "gap-c1");
        assertThat(gap.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(gap.at("/completeness/status").asText()).isEqualTo("NOT_GUARANTEED");
        assertThat(gap.at("/completeness/signals/0/signal").asText()).isEqualTo("GAP");
        panel.setCompletenessEnabled(false);
        assertThat(row(ok("/capture-panel?size=100", token("admin.gapstale")), "gapstale-c1").get("status").asText()).isEqualTo("ATRASADA");

        // CA-ATR-06 / CT-04 / CT-05: modo NSU, sentinela desligada x ligada
        nsuProperties.setSentinelCountEnabled(false);
        JsonNode nsuOff = ok("/capture-panel?size=100", token("admin.nsumode"));
        assertThat(row(nsuOff, "nsumode-never").get("status").asText()).isEqualTo("EM_DIA");
        assertThat(nul(row(nsuOff, "nsumode-never").at("/channels/SIEG/freshness/limitHours"))).isTrue();
        assertThat(row(nsuOff, "nsumode-never").at("/channels/SIEG/freshness/info").asText()).startsWith("Total do SIEG ainda não conferido");
        assertThat(row(nsuOff, "nsumode-10d").get("status").asText()).as("10 dias com sentinela desligada").isEqualTo("EM_DIA");
        assertThat(row(nsuOff, "nsumode-10d").at("/channels/SIEG/mode").asText()).isEqualTo("NSU");
        nsuProperties.setSentinelCountEnabled(true);
        JsonNode nsuOn = ok("/capture-panel?size=100", token("admin.nsumode"));
        assertThat(row(nsuOn, "nsumode-never").get("status").asText()).isEqualTo("ATRASADA");
        assertThat(row(nsuOn, "nsumode-never").get("statusReason").asText()).startsWith("Total do SIEG ainda não conferido");
        assertThat(row(nsuOn, "nsumode-10d").get("status").asText()).isEqualTo("ATRASADA");
        nsuProperties.setSentinelCountEnabled(false);

        // CA-ATR-08: primeira carga em andamento = base PERIOD
        JsonNode first = row(ok("/capture-panel?size=100", token("admin.first")), "first-c1");
        assertThat(first.at("/channels/SIEG/freshness/basis").asText()).isEqualTo("PERIOD");
        assertThat(first.get("status").asText()).isEqualTo("ATRASADA");

        // bloqueado: BLOQUEADA, nada de NSU
        JsonNode blocked = row(ok("/capture-panel?size=100", token("admin.blocked")), "blocked-c1");
        assertThat(blocked.get("status").asText()).isEqualTo("BLOQUEADA");

        // CA-ATR-07 / CA-ATR-09 / CT-06: escritorio sem NSU, fila grande (lote 1, 5 min)
        JsonNode platformQueue = ok("/platform/capture-panel?size=1&firmId=" + firms.get("period"), token("csadmin"));
        long lap = platformQueue.at("/queue/theoreticalLapMinutes").asLong();
        long limit = Math.max(24 * 60, Math.ceilDiv(lap * 125, 100));
        System.out.println("QA-ATR lap=" + lap + " limitMin=" + limit + " elegiveis~" + (lap / 5));
        assertThat(lap).isGreaterThan(24 * 60);
        assertThat(platformQueue.at("/queue/slow").asBoolean()).isTrue();
        verified(companies.get("period-limit"), limit);
        verified(companies.get("period-over"), limit + 1);
        assertThat(platformQueue.at("/queue/slowMessage").asText())
                .isEqualTo("A fila do SIEG leva cerca de " + Math.ceilDiv(lap, 60) + " h por volta, acima da meta de 24 h; empresas sem NSU podem ficar até esse tempo sem nota nova");
        JsonNode periodView = ok("/capture-panel?size=100", token("admin.period"));
        assertThat(periodView.at("/queue/slow").asBoolean()).isTrue();
        assertThat(periodView.at("/queue/slowMessage").asText()).isEqualTo("A fila do SIEG está levando mais de 24 h por volta");
        assertThat(nul(periodView.at("/queue/theoreticalLapMinutes"))).as("escritorio sem numeros da plataforma").isTrue();
        // as 3 empresas de teste da fila estao na primeira pagina (nome ordena)? pega por id no detalhe
        JsonNode atLimit = ok("/capture-panel/companies/" + companies.get("period-limit"), token("admin.period"));
        JsonNode overLimit = ok("/capture-panel/companies/" + companies.get("period-over"), token("admin.period"));
        JsonNode h27 = ok("/capture-panel/companies/" + companies.get("period-27h"), token("admin.period"));
        assertThat(h27.get("status").asText()).as("27 h na fila lenta: nao perdeu a vez").isEqualTo("EM_DIA");
        assertThat(atLimit.get("status").asText()).as("exatamente no limite").isEqualTo("EM_DIA");
        assertThat(overLimit.get("status").asText()).as("1 min acima do limite").isEqualTo("ATRASADA");
        assertThat(atLimit.at("/channels/SIEG/freshness/basis").asText()).isEqualTo("PERIOD");
        assertThat(atLimit.at("/channels/SIEG/freshness/limitHours").asInt()).isEqualTo((int) Math.ceilDiv(limit, 60));
        assertThat(overLimit.get("statusReason").asText()).startsWith("Sem verificação completa há ");
        // chave desligada, mesma empresa de 27 h: ATRASADA
        setKey(false);
        assertThat(ok("/capture-panel/companies/" + companies.get("period-27h"), token("admin.period")).get("status").asText()).isEqualTo("ATRASADA");
        setKey(true);

        // fila lenta nao vale com a fila parada: STALLED ganha
        // (nao simulado aqui; coberto pelo teste do dev)

        // CA-ATR-13 / acesso
        assertThat(call("GET", "/capture-panel", null).status()).isEqualTo(401);
        assertThat(call("GET", "/capture-panel", token("admin.ok")).status()).isEqualTo(200);
        assertThat(call("GET", "/capture-panel", token("gestao.ok")).status()).isEqualTo(403);
        JsonNode fiscal = ok("/capture-panel?size=100", token("fiscal.ok"));
        assertThat(ids(fiscal)).containsExactly(companies.get("ok-c27"));
        assertThat(call("GET", "/capture-panel/companies/" + companies.get("ok-c48"), token("fiscal.ok")).status()).as("fora da carteira").isEqualTo(404);
        assertThat(call("GET", "/capture-panel/companies/" + companies.get("stale150-c1"), token("admin.ok")).status()).as("outro escritorio").isEqualTo(404);
        assertThat(call("GET", "/capture-panel/companies/" + companies.get("stale150-c1"), token("fiscal.ok")).status()).isEqualTo(404);
        assertThat(ids(ok("/capture-panel?size=100", token("admin.ok")))).doesNotContain(companies.get("stale150-c1"));
        assertThat(row(ok("/capture-panel?size=100", token("admin.ok")), "ok-c27").get("status").asText()).isEqualTo("EM_DIA");
        assertThat(call("GET", "/capture-panel?tipo=LIXO%27%20OR%201%3D1", token("admin.ok")).status()).isEqualTo(400);
        assertThat(call("GET", "/capture-panel?situacao=%27%20OR%201%3D1%20--", token("admin.ok")).status()).isEqualTo(400);

        // plataforma: mesmas situacoes, sem CNPJ
        Resp platform = call("GET", "/platform/capture-panel?size=100&firmId=" + firms.get("stale150"), token("csadmin"));
        assertThat(platform.status()).isEqualTo(200);
        assertThat(platform.raw()).contains("Captura pelo NSU parada");
        for (String c : cnpjs) {
            assertThat(platform.raw()).doesNotContain(c);
        }
        Resp platformAll = call("GET", "/platform/capture-panel?size=100", token("csadmin"));
        assertThat(platformAll.status()).isEqualTo(200);
        for (String c : cnpjs) {
            assertThat(platformAll.raw()).doesNotContain(c);
        }
        assertThat(call("GET", "/platform/capture-panel", token("admin.ok")).status()).isEqualTo(403);

        // logs da lista: so ids e contagens
        assertThat(logs.list).anySatisfy(e -> assertThat(e.getFormattedMessage()).startsWith("capture.panel.late firm=" + firms.get("stale150")));
    }

    @Test
    void queriesAndLatencyDoNotDependOnTheNumberOfCompanies() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("qa.perf") && !Boolean.getBoolean("qa.serve"));
        seed();
        String small = token("admin.ok");
        String big = token("admin.period");
        int runs = Integer.getInteger("qa.perf.runs", 40);
        for (boolean key : List.of(false, true)) {
            setKey(key);
            for (String size : List.of("3", "100")) {
                for (String who : List.of("small", "big")) {
                    String t = who.equals("small") ? small : big;
                    ok("/capture-panel?size=" + size, t);
                    StringBuilder sel = new StringBuilder();
                    jdbc.execute("SET GLOBAL log_output = 'TABLE'");
                    jdbc.execute("SET GLOBAL general_log = 'ON'");
                    for (int r = 0; r < 4; r++) {
                        jdbc.execute("TRUNCATE TABLE mysql.general_log");
                        ok("/capture-panel?size=" + size, t);
                        List<String> stmts = jdbc.queryForList("SELECT CONVERT(argument USING utf8mb4) FROM mysql.general_log WHERE command_type IN ('Query','Execute')"
                                + " AND argument NOT LIKE '%general_log%' AND LOWER(CONVERT(argument USING utf8mb4)) LIKE 'select%' AND CONVERT(argument USING utf8mb4) NOT LIKE '%@@session%' AND LOWER(CONVERT(argument USING utf8mb4)) NOT REGEXP 'information_schema|performance_schema|flyway|taxify_fdmig|^select version|from users u1_0|user_access_profiles|table_cat'", String.class);
                        sel.append(stmts.size()).append(',');
                        if (r == 3) {
                            Files.writeString(Path.of(System.getProperty("java.io.tmpdir"), "qa-sel-" + key + "-" + who + "-" + size + ".txt"), String.join("|", stmts));
                        }
                    }
                    jdbc.execute("SET GLOBAL general_log = 'OFF'");
                    String selects = sel.toString();
                    List<Long> times = new ArrayList<>();
                    for (int i = 0; i < runs; i++) {
                        long s = System.nanoTime();
                        ok("/capture-panel?size=" + size, t);
                        times.add((System.nanoTime() - s) / 1_000_000);
                    }
                    Collections.sort(times);
                    System.out.println("QA-PERF key=" + key + " firm=" + who + " size=" + size + " selects=" + selects + " p50="
                            + times.get(times.size() / 2) + "ms p95=" + times.get((int) (times.size() * 0.95) - 1) + "ms");
                }
            }
        }
        setKey(true);
        // plataforma com todos os escritorios (CT-16)
        long before = comSelect();
        ok("/platform/capture-panel?size=100", token("csadmin"));
        System.out.println("QA-PERF platform selects=" + (comSelect() - before));
    }

    /** Sobe a massa com a chave ligada e fica de pe (porta no log) ate existir o arquivo -Dqa.serveStop; para o front integrado. */
    @Test
    void serveForTheFront() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("qa.serve"));
        seed();
        setKey(true);
        System.out.println("QA-SERVE port=" + port);
        Path stop = Path.of(System.getProperty("qa.serveStop"));
        for (int i = 0; i < 3600 && !Files.exists(stop); i++) {
            Thread.sleep(1000);
        }
    }

    private long comSelect() {
        return Long.parseLong(String.valueOf(jdbc.queryForMap("SHOW GLOBAL STATUS LIKE 'Com_select'").get("Value")));
    }

    // ============================================================================================ massa

    private boolean hasKey() {
        try {
            panel.getClass().getMethod("setLateByCaptureEnabled", boolean.class);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    private void seed() {
        firm("platform", null);
        user(firms.get("platform"), "csadmin", "ADMIN", null);

        // ok: PARALLEL, NSU em dia ha 5 min
        firm("ok", "ACTIVE");
        stream("ok", 5, 0, null, true, false);
        co("ok-c27", "ok", 27 * 60L);
        co("ok-c48", "ok", 48 * 60L);
        co("ok-c48p", "ok", 48 * 60L + 1);
        co("ok-never", "ok", null);
        user(firms.get("ok"), "admin.ok", "ADMIN", null);
        for (int i = 0; i < Integer.getInteger("qa.ok.extra", 0); i++) {
            co("ok-extra-" + String.format("%03d", i), "ok", 27 * 60L);
        }
        String fiscal = user(firms.get("ok"), "fiscal.ok", "EMPLOYEE", "FISCAL");
        user(firms.get("ok"), "gestao.ok", "EMPLOYEE", "MANAGEMENT");
        portfolio(fiscal, companies.get("ok-c27"));

        firm("stale150", "ACTIVE");
        stream("stale150", 150, 0, null, true, false);
        co("stale150-c1", "stale150", 60L);
        co("stale150-c2", "stale150", 60L);
        user(firms.get("stale150"), "admin.stale150", "ADMIN", null);

        for (int minutes : List.of(120, 121, 45)) {
            String k = "s" + minutes;
            firm(k, "ACTIVE");
            stream(k, minutes, 0, null, true, false);
            co(k + "-c1", k, 60L);
            user(firms.get(k), "admin." + k, "ADMIN", null);
        }

        firm("cred", "ACTIVE");
        stream("cred", 150, 0, "PROVIDER_AUTH_FAILED", true, false);
        co("cred-c1", "cred", 60L);
        user(firms.get("cred"), "admin.cred", "ADMIN", null);

        firm("fail6", "ACTIVE");
        stream("fail6", 5, 6, null, true, false);
        co("fail6-c1", "fail6", 60L);
        user(firms.get("fail6"), "admin.fail6", "ADMIN", null);
        firm("fail5", "ACTIVE");
        stream("fail5", 5, 5, null, true, false);
        co("fail5-c1", "fail5", 60L);
        user(firms.get("fail5"), "admin.fail5", "ADMIN", null);

        firm("gap", "ACTIVE");
        String gapStream = stream("gap", 5, 0, null, true, false);
        jdbc.update("UPDATE capture_stream SET gap_from = 1200, gap_to = 1210 WHERE id = ?", gapStream);
        String gapCo = co("gap-c1", "gap", 60L);
        notes(gapCo, 2);
        user(firms.get("gap"), "admin.gap", "ADMIN", null);
        firm("gapstale", "ACTIVE");
        String gs = stream("gapstale", 150, 0, null, true, false);
        jdbc.update("UPDATE capture_stream SET gap_from = 1200, gap_to = 1210 WHERE id = ?", gs);
        co("gapstale-c1", "gapstale", 60L);
        user(firms.get("gapstale"), "admin.gapstale", "ADMIN", null);

        // modo NSU (saida aprovada)
        firm("nsumode", "ACTIVE");
        stream("nsumode", 5, 0, null, true, true);
        co("nsumode-never", "nsumode", null);
        co("nsumode-10d", "nsumode", 10 * 24 * 60L);
        user(firms.get("nsumode"), "admin.nsumode", "ADMIN", null);

        // primeira carga em andamento
        firm("first", "ACTIVE");
        stream("first", 5, 0, null, false, false);
        co("first-c1", "first", 40 * 60L);
        user(firms.get("first"), "admin.first", "ADMIN", null);

        // bloqueado com NSU parado
        firm("blocked", "BLOCKED");
        stream("blocked", 300, 0, null, true, false);
        co("blocked-c1", "blocked", 60L);
        user(firms.get("blocked"), "admin.blocked", "ADMIN", null);

        // sem NSU, 300 empresas, fila de lote 1 a cada 5 min
        syncProperties.setBatchSize(1);
        firm("period", "ACTIVE");
        user(firms.get("period"), "admin.period", "ADMIN", null);
        int n = Integer.getInteger("qa.period.companies", 300);
        for (int i = 0; i < n; i++) {
            co("period-" + String.format("%03d", i), "period", 60L);
        }
        co("period-27h", "period", 27 * 60L);
        co("period-limit", "period", 60L);
        co("period-over", "period", 60L);
    }

    private String inList() {
        List<String> quoted = new ArrayList<>();
        firms.forEach((k, v) -> quoted.add("'" + v + "'"));
        return String.join(",", quoted);
    }

    private String firm(String key, String status) {
        String id = UUID.nameUUIDFromBytes(("qaatr:" + key).getBytes(StandardCharsets.UTF_8)).toString();
        if (key.equals("platform")) {
            id = PLATFORM_FIRM;
        }
        firms.put(key, id);
        removeFirm(id);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id,
                Timestamp.valueOf(NOW), "Escritorio " + key + " QAATR");
        if (status != null) {
            jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                    + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, status, Timestamp.valueOf(NOW));
            plan(id);
        }
        return id;
    }

    private final Map<String, String> plans = new TreeMap<>();
    private int attemptSeq;

    private void plan(String firm) {
        String id = UUID.nameUUIDFromBytes(("qaatr-plan:" + firm).getBytes(StandardCharsets.UTF_8)).toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano Teste', ?)",
                id, Timestamp.valueOf(NOW), firm);
        for (PlanServiceEnum service : List.of(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION)) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        plans.put(firm, id);
    }

    /** Stream do NSU do escritorio: minutos desde que ficou em dia, falhas seguidas, codigo de falha, primeira carga feita, saida aprovada. */
    private String stream(String key, int upToDateMinutesAgo, int failures, String failureCode, boolean firstLoadDone, boolean exitApproved) {
        UUID firm = UUID.fromString(firms.get(key));
        providerRepository.upsert(firm, "SIEG", "NSU", true, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 20), "qa", NOW);
        CaptureStreamRepository.Stream s = streamRepository.ensureFirmStream(firm, "SIEG", "NSU", NOW.atZone(RECIFE).toInstant());
        jdbc.update("UPDATE capture_stream SET first_load_done_at = ?, last_up_to_date_at = ?, consecutive_failures = ?, failure_code = ? WHERE id = ?",
                firstLoadDone ? utc(NOW.minusDays(3)) : null, utc(NOW.minusMinutes(upToDateMinutesAgo)), failures, failureCode, s.id());
        if (exitApproved) {
            jdbc.update("UPDATE firm_capture_providers SET parallel_exit_approved_at = ?, parallel_exit_approved_by = 'qa', parallel_exit_kind = 'MANUAL'"
                    + " WHERE accounting_firm_id = ?", utc(NOW.minusDays(1)), firm.toString());
        }
        streams.put(key, s.id());
        return s.id();
    }

    private static Timestamp utc(LocalDateTime recife) {
        Instant instant = recife.atZone(RECIFE).toInstant();
        return Timestamp.valueOf(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    private String co(String key, String firmKey, Long verifiedAgoMinutes) {
        String id = UUID.nameUUIDFromBytes(("qaatr-co:" + key).getBytes(StandardCharsets.UTF_8)).toString();
        companies.put(key, id);
        String name = "Empresa " + key + " Exemplo Ltda";
        companyNames.add(name);
        String cnpj = cnpj(String.format("%08d", 40000000 + Math.abs(key.hashCode()) % 9000000), "0001");
        cnpjs.add(cnpj);
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE')", id, now, firms.get(firmKey), document, name);
        String plan = plans.get(firms.get(firmKey));
        if (plan != null) {
            jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                    + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                    java.sql.Date.valueOf(LocalDate.of(2026, 1, 1)), java.sql.Date.valueOf(LocalDate.of(2027, 12, 31)), id, plan);
        }
        verified(id, verifiedAgoMinutes);
        return id;
    }

    /** Controle da fila + contagens dos dois lados (nada falta), conferidas ha {@code minutes}; nulo = nunca contada. */
    private void verified(String companyId, Long minutes) {
        jdbc.update("DELETE FROM capture_period_counts WHERE company_id = ?", companyId);
        jdbc.update("DELETE FROM fiscal_xml_sync_control WHERE company_id = ?", companyId);
        jdbc.update("INSERT INTO fiscal_xml_sync_control (id, company_id, deleted, created_by, created_date, last_attempt_at,"
                + " received_events_checked_on, issued_events_checked_on, service_invoices_checked_on)"
                + " VALUES (?, ?, 0, 'qa', ?, ?, ?, ?, ?)", UUID.randomUUID().toString(), companyId, Timestamp.valueOf(NOW),
                Timestamp.valueOf(NOW.minusMinutes(20).minusSeconds(attemptSeq++)), java.sql.Date.valueOf(NOW.toLocalDate()), java.sql.Date.valueOf(NOW.toLocalDate()),
                java.sql.Date.valueOf(NOW.toLocalDate()));
        if (minutes == null) {
            return;
        }
        LocalDateTime checkedAt = NOW.minusMinutes(minutes);
        for (String side : List.of("RECEIVED", "ISSUED")) {
            int total = side.equals("RECEIVED") && companies.containsValue(companyId) && companyId.equals(companies.get("gap-c1")) ? 2 : 0;
            jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                    + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by, created_date, deleted)"
                    + " VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-12', ?, ?, ?, ?, ?, ?, 'qa', ?, 0)",
                    UUID.randomUUID().toString(), companyId, side, java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)),
                    java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)), total, Timestamp.valueOf(checkedAt), total, Timestamp.valueOf(checkedAt),
                    Timestamp.valueOf(NOW));
        }
    }

    private void notes(String company, int count) {
        for (int i = 0; i < count; i++) {
            String id = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                    + " xml_file_path, direction, company_role, status, metadata_version, issue_date)"
                    + " VALUES (?, 0, ?, 'qa', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', 'INBOUND', 'RECIPIENT', 'AUTHORIZED', 0, ?)",
                    id, Timestamp.valueOf(NOW), company, Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 12, 0)));
            jdbc.update("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at, last_seen_at)"
                    + " VALUES (?, ?, ?, 'SIEG', 'NSU', ?, ?)", UUID.randomUUID().toString(), id, company,
                    Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 12, 0)), Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 12, 0)));
        }
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.nameUUIDFromBytes(("qaatr-user:" + login).getBytes(StandardCharsets.UTF_8)).toString();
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

    private void cleanAll() {
        List<String> all = new ArrayList<>(List.of(PLATFORM_FIRM));
        for (String key : List.of("ok", "stale150", "s120", "s121", "s45", "cred", "fail6", "fail5", "gap", "gapstale", "nsumode", "first", "blocked", "period")) {
            all.add(UUID.nameUUIDFromBytes(("qaatr:" + key).getBytes(StandardCharsets.UTF_8)).toString());
        }
        all.forEach(this::removeFirm);
        firms.clear();
        plans.clear();
    }

    private void removeFirm(String firm) {
        for (String company : jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm)) {
            for (String table : List.of("fiscal_xml_sync_control", "sefaz_dist_control", "company_certificates", "fiscal_document_sources",
                    "fiscal_documents", "fiscal_document_day_counts", "capture_count_stale", "capture_period_counts", "subscriptions",
                    "users_companies", "capture_stage_status")) {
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

    private final Map<String, String> tokens = new TreeMap<>();

    private String token(String login) throws Exception {
        String cached = tokens.get(login);
        if (cached != null) {
            return cached;
        }
        String auth = Base64.getEncoder().encodeToString((PREFIX + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(String.format(BASE, port) + "/auth"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        String t = json.readTree(response.body()).get("token").asText();
        tokens.put(login, t);
        return t;
    }

    private static boolean nul(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode();
    }

    private List<String> ids(JsonNode view) {
        List<String> out = new ArrayList<>();
        view.at("/page/content").forEach(r -> out.add(r.get("companyId").asText()));
        return out;
    }

    private JsonNode row(JsonNode view, String key) {
        String id = companies.get(key);
        for (JsonNode r : view.at("/page/content")) {
            if (r.get("companyId").asText().equals(id)) {
                return r;
            }
        }
        throw new AssertionError(key + " fora da pagina");
    }

    private String normalize(JsonNode node) throws Exception {
        Object tree = json.treeToValue(node, Object.class);
        return json.writerWithDefaultPrettyPrinter().writeValueAsString(strip(tree));
    }

    @SuppressWarnings("unchecked")
    private static Object strip(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> out = new TreeMap<>();
            ((Map<String, Object>) m).forEach((k, v) -> {
                if (v != null) {
                    out.put(k, strip(v));
                }
            });
            return out;
        }
        if (o instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            l.forEach(v -> out.add(strip(v)));
            return out;
        }
        return o;
    }
}
