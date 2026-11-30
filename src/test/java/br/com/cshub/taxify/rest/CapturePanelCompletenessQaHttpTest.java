package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.service.capture.CaptureDocumentCountMaintenance;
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
import java.nio.file.Files;
import java.nio.file.Path;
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
 * QA da completude do painel da captura (spec 2026-11-30) por HTTP real, com numeros sinteticos da spec (CA-16 a 20, CT-02,
 * CT-04, CT-14, CT-17) e um oraculo em SQL puro (contagem direta em fiscal_documents) para conferir o "presente" da API.
 * Ids fixos (derivados do nome), para a mesma massa poder rodar no master e a resposta com a chave desligada ser comparada.
 *
 * <p>Propriedades de sistema: {@code qa.dumpDir} grava as respostas normalizadas (sem nulos) da chave desligada;
 * {@code qa.keep=true} nao apaga a massa (para o front); {@code qa.perf=true} roda so a medicao de desempenho (CT-18).
 * So roda com DB_HOST=localhost. Dados ficticios.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=qacmp.csadmin",
        "taxify.platform.firm-id=" + CapturePanelCompletenessQaHttpTest.PLATFORM_FIRM,
        "taxify.capture-panel.platform-enabled=true",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-",
        "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-", "fiscal-xml.sync.reference-date=2026-11-27"
})
class CapturePanelCompletenessQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000c0de9";
    private static final String BASE = "http://localhost:%d/taxify-service/api/v1";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final String PREFIX = "qacmp.";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 30, 10, 0);
    private static final LocalDateTime COUNTED = LocalDateTime.of(2026, 11, 30, 8, 12);
    private static final boolean KEEP = Boolean.getBoolean("qa.keep");

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaCmpClock() {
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
    private CaptureStreamRepository streamRepository;
    @Autowired
    private FirmCaptureProviderRepository providerRepository;
    @Autowired
    private CaptureDocumentCountMaintenance counters;

    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<String, String> ids = new TreeMap<>();
    private String firmA;
    private String firmB;
    private String firmC;
    private String firmD;
    private String plan;

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        clock.set(NOW);
        firmA = fixed("firm-a");
        firmB = fixed("firm-b");
        firmC = fixed("firm-c");
        firmD = fixed("firm-d");
        for (String f : List.of(firmA, firmB, firmC, firmD, PLATFORM_FIRM)) {
            removeFirm(f);
        }
    }

    @AfterEach
    void tearDown() {
        panel.setCompletenessEnabled(false);
        panel.setCompletenessCountersEnabled(false);
        clock.set(NOW);
        if (!KEEP) {
            for (String f : List.of(firmA, firmB, firmC, firmD, PLATFORM_FIRM)) {
                removeFirm(f);
            }
        }
    }

    // ============================================================================================ cenarios da spec

    @Test
    void completenessScenariosOverRealHttp() throws Exception {
        Assumptions.assumeFalse(Boolean.getBoolean("qa.perf"));
        seed();
        String carla = token("carla.admin");
        String ana = token("ana.fiscal");

        // ---- chave desligada: campos novos nulos, situacao pelo importado; grava o dump para comparar com o master
        panel.setCompletenessEnabled(false);
        JsonNode off = ok("/capture-panel?size=100", carla);
        for (JsonNode row : off.at("/page/content")) {
            assertThat(row.get("completeness") == null || row.get("completeness").isNull()).as(row.get("companyName").asText()).isTrue();
            assertThat(row.at("/channels/SIEG/issued/present").isMissingNode() || row.at("/channels/SIEG/issued/present").isNull()).isTrue();
        }
        assertThat(off.at("/summary/completeness").isMissingNode() || off.at("/summary/completeness").isNull()).isTrue();
        assertThat(ok("/capture-panel?size=100&completude=MISSING", carla).at("/page/totalElements").asInt())
                .as("com a chave desligada o filtro e ignorado").isEqualTo(off.at("/page/totalElements").asInt());
        String dumpDir = System.getProperty("qa.dumpDir");
        if (dumpDir != null) {
            Files.createDirectories(Path.of(dumpDir));
            Files.writeString(Path.of(dumpDir, "list.json"), normalize(off));
            for (String key : ids.keySet()) {
                if (key.startsWith("co-")) {
                    Resp r = call("GET", "/capture-panel/companies/" + ids.get(key), carla);
                    Files.writeString(Path.of(dumpDir, "detail-" + key + ".json"), normalize(json.readTree(r.raw())));
                }
            }
            Files.writeString(Path.of(dumpDir, "list-fiscal.json"), normalize(ok("/capture-panel?size=100", ana)));
        }
        // no master/feature sem a chave, P4: "Faltam 2 NF-e emitidas" pelo importado (2), nao pelo presente
        assertThat(row(off, "co-p1").get("status").asText()).isEqualTo("PENDENTE");
        assertThat(row(off, "co-p1").get("statusReason").asText()).isEqualTo("Faltam 1000 NF-e emitidas");

        // ---- chave ligada
        panel.setCompletenessEnabled(true);
        JsonNode on = ok("/capture-panel?size=100", carla);

        // CA-16: quatro empresas de producao com numeros sinteticos
        assertThat(row(on, "co-p1").at("/channels/SIEG/issued/present").asInt()).isEqualTo(1020);
        assertThat(row(on, "co-p1").at("/channels/SIEG/issued/missing").asInt()).isZero();
        assertThat(row(on, "co-p1").at("/completeness/status").asText()).isEqualTo("COMPLETE");
        assertThat(row(on, "co-p1").get("status").asText()).isEqualTo("EM_DIA");
        assertThat(row(on, "co-p2").at("/channels/SIEG/issued/missing").asInt()).isEqualTo(2);
        assertThat(row(on, "co-p2").at("/completeness/status").asText()).isEqualTo("MISSING");
        assertThat(row(on, "co-p2").at("/completeness/text").asText()).isEqualTo("Faltam 2 NF-e emitidas, segundo o SIEG");
        assertThat(row(on, "co-p2").get("status").asText()).isEqualTo("PENDENTE");
        assertThat(row(on, "co-p3").at("/completeness/status").asText()).isEqualTo("COMPLETE");
        // P4: borda de fuso. 279 + 1 as 29/11 20:59 contam; 29/11 21:00 e 30/11 21:30 (Recife) nao (CA-04 / CT-04)
        assertThat(row(on, "co-p4").at("/channels/SIEG/issued/present").asInt()).isEqualTo(280);
        assertThat(row(on, "co-p4").at("/channels/SIEG/issued/missing").asInt()).isEqualTo(20);
        assertThat(row(on, "co-p4").at("/completeness/text").asText()).isEqualTo("Faltam 20 NF-e emitidas, segundo o SIEG");
        // CA-17: stored_any 1 velho, presente vem dos documentos
        assertThat(jdbc.queryForObject("SELECT stored_any_source_total FROM capture_period_counts WHERE company_id = ? AND side = 'ISSUED'"
                + " AND document_type = 'NFE'", Integer.class, ids.get("co-p1"))).isEqualTo(1);

        // CA-18: lado misturado
        JsonNode mixed = row(on, "co-mixed");
        assertThat(mixed.at("/channels/SIEG/issued/present").asInt()).isEqualTo(1400);
        assertThat(mixed.at("/channels/SIEG/received/present").asInt()).isEqualTo(1420);
        assertThat(mixed.at("/completeness/status").asText()).isEqualTo("COMPLETE");

        // CA-19 / CT-20: total do SIEG velho (contado em 27/11), janela ate 29/11
        JsonNode stale = ok("/capture-panel/companies/" + ids.get("co-stale"), carla);
        JsonNode staleRow = matrix(stale, "NFE", "ISSUED", "2026-11");
        assertThat(staleRow.get("present").asInt()).isEqualTo(117);
        assertThat(staleRow.get("missing").asInt()).isZero();
        assertThat(staleRow.get("referenceStale").asBoolean()).isTrue();
        assertThat(staleRow.get("status").asText()).isEqualTo("COMPLETE");
        assertThat(staleRow.get("windowTo").asText()).isEqualTo("2026-11-27");

        // CT-02 / CA-09 / CA-20: recebidas por origem; outras participacoes
        JsonNode detail = ok("/capture-panel/companies/" + ids.get("co-origins"), carla);
        JsonNode received = matrix(detail, "NFE", "RECEIVED", "2026-11");
        assertThat(received.get("present").asInt()).isEqualTo(2500);
        assertThat(received.get("missing").asInt()).isEqualTo(2);
        assertThat(received.get("status").asText()).isEqualTo("MISSING");
        Map<String, Integer> by = new TreeMap<>();
        received.get("bySource").forEach(o -> by.put(o.get("source").asText(), o.get("count").asInt()));
        assertThat(by).containsEntry("SIEG_PERIOD", 150).containsEntry("SIEG_NSU", 2350).containsEntry("SEFAZ", 40);
        assertThat(received.get("siegDelivered").asInt()).isEqualTo(2500);
        JsonNode other = matrix(detail, "NFE", "OTHER_ROLES", "2026-11");
        assertThat(other.get("present").asInt()).isEqualTo(60);
        assertThat(other.get("status") == null || other.get("status").isNull()).isTrue();
        assertThat(detail.at("/status").asText()).isEqualTo("PENDENTE");
        assertThat(detail.at("/statusReason").asText()).isEqualTo("Faltam 2 NF-e recebidas");

        // CA-15: sem SIEG
        assertThat(row(on, "co-nosieg").at("/completeness/status").asText()).isEqualTo("NO_REFERENCE");
        assertThat(row(on, "co-nosieg").at("/completeness/text").asText()).isEqualTo("Sem total de referência");
        JsonNode noSieg = matrix(ok("/capture-panel/companies/" + ids.get("co-nosieg"), carla), "NFE", "RECEIVED", "2026-11");
        assertThat(noSieg.get("present").asInt()).isEqualTo(40);
        assertThat(noSieg.get("reason").asText()).isEqualTo("a empresa não usa o SIEG");

        // oraculo em SQL puro: o presente da API = contagem direta na janela [10/31 21:00, 11/29 21:00)
        for (String key : List.of("co-p1", "co-p2", "co-p3", "co-p4", "co-mixed")) {
            for (String role : List.of("ISSUER", "RECIPIENT")) {
                int sql = jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ? AND document_type = 'NFE'"
                                + " AND deleted = 0 AND company_role = ? AND issue_date >= '2026-10-31 21:00:00'"
                                + " AND issue_date < '2026-11-29 21:00:00'", Integer.class, ids.get(key), role);
                String side = "ISSUER".equals(role) ? "issued" : "received";
                int api = row(on, key).at("/channels/SIEG/" + side + "/present").asInt();
                assertThat(api).as(key + " " + side).isEqualTo(sql);
            }
        }

        // resumo e filtro (CT-17): o resumo sobre toda a base, o filtro depois da avaliacao
        Map<String, Integer> expected = new TreeMap<>();
        for (JsonNode r : on.at("/page/content")) {
            expected.merge(r.at("/completeness/status").asText(), 1, Integer::sum);
        }
        for (String s : List.of("COMPLETE", "MISSING", "NOT_GUARANTEED", "NO_REFERENCE")) {
            assertThat(on.at("/summary/completeness/" + s).asInt()).as("resumo " + s).isEqualTo(expected.getOrDefault(s, 0));
        }
        JsonNode missingOnly = ok("/capture-panel?size=100&completude=MISSING", carla);
        assertThat(missingOnly.at("/page/totalElements").asInt()).isEqualTo(expected.get("MISSING"));
        assertThat(missingOnly.at("/summary/completeness/COMPLETE").asInt()).isEqualTo(expected.get("COMPLETE"));
        for (JsonNode r : missingOnly.at("/page/content")) {
            assertThat(r.at("/completeness/status").asText()).isEqualTo("MISSING");
        }
        assertThat(ok("/capture-panel?size=100&completude=MISSING&completude=NO_REFERENCE", carla).at("/page/totalElements").asInt())
                .isEqualTo(expected.get("MISSING") + expected.get("NO_REFERENCE"));
        assertThat(call("GET", "/capture-panel?completude=LIXO", carla).status()).isEqualTo(400);
        assertThat(call("GET", "/capture-panel?completude=%27%20OR%201%3D1%20--", carla).status()).isEqualTo(400);

        // acesso e isolamento
        assertThat(call("GET", "/capture-panel", null).status()).isEqualTo(401);
        assertThat(call("GET", "/capture-panel/companies/" + ids.get("co-p1"), null).status()).isEqualTo(401);
        assertThat(call("GET", "/capture-panel", token("davi.gestao")).status()).isEqualTo(403);
        // FISCAL: so P1 e P2 na carteira
        JsonNode anaList = ok("/capture-panel?size=100", ana);
        assertThat(idsOf(anaList)).containsExactlyInAnyOrder(ids.get("co-p1"), ids.get("co-p2"));
        assertThat(anaList.at("/summary/completeness/COMPLETE").asInt() + anaList.at("/summary/completeness/MISSING").asInt()).isEqualTo(2);
        Resp outside = call("GET", "/capture-panel/companies/" + ids.get("co-p3"), ana);
        assertThat(outside.status()).isEqualTo(404);
        assertThat(outside.raw()).doesNotContain("completeness").doesNotContain("present");
        // outro escritorio ativo (D) nao enxerga as empresas de A e vice-versa
        String dAdmin = token("admin.delta");
        Resp cross = call("GET", "/capture-panel/companies/" + ids.get("co-p1"), dAdmin);
        assertThat(cross.status()).isEqualTo(404);
        assertThat(cross.raw()).doesNotContain("completeness");
        assertThat(call("GET", "/capture-panel/companies/" + ids.get("co-delta"), carla).status()).isEqualTo(404);
        assertThat(idsOf(ok("/capture-panel?size=100", dAdmin))).containsExactly(ids.get("co-delta"));

        // lacuna de NSU (firma C) -> NOT_GUARANTEED, sem falta
        String cAdmin = token("admin.gama");
        JsonNode gap = row(ok("/capture-panel", cAdmin), "co-gap");
        assertThat(gap.at("/completeness/status").asText()).isEqualTo("NOT_GUARANTEED");
        assertThat(gap.at("/completeness/signals/0/signal").asText()).isEqualTo("GAP");
        assertThat(gap.at("/completeness/signals/0/text").asText())
                .isEqualTo("Lacuna de NSU 1200–1210 sem recuperação: pode faltar nota desta empresa");

        // escritorio bloqueado: situacao BLOQUEADA, completude calculada, leitura funciona
        JsonNode blocked = row(ok("/capture-panel", token("admin.beta")), "co-blocked");
        assertThat(blocked.get("status").asText()).isEqualTo("BLOQUEADA");
        assertThat(blocked.at("/completeness/status").asText()).isEqualTo("MISSING");

        // plataforma: mesmas contagens, nunca CNPJ
        String csadmin = token("csadmin");
        Resp platform = call("GET", "/platform/capture-panel?size=100", csadmin);
        assertThat(platform.status()).isEqualTo(200);
        List<String> cnpjs = jdbc.queryForList("SELECT d.number FROM documents d JOIN companies c ON c.document_id = d.id"
                + " WHERE c.accounting_firm_id IN (?, ?, ?, ?)", String.class, firmA, firmB, firmC, firmD);
        assertThat(cnpjs).isNotEmpty();
        for (String n : cnpjs) {
            assertThat(platform.raw()).doesNotContain(n);
            assertThat(platform.raw()).doesNotContain(n.substring(0, 8) + "/");
        }
        assertThat(platform.raw()).contains("\"completeness\"");
        Resp platformDetail = call("GET", "/platform/capture-panel/companies/" + ids.get("co-origins"), csadmin);
        assertThat(platformDetail.status()).isEqualTo(200);
        for (String n : cnpjs) {
            assertThat(platformDetail.raw()).doesNotContain(n);
        }

        // CA-14: virada para 01/12, novembro fechado sem janela, faltam 3 emitidas
        clock.set(LocalDateTime.of(2026, 12, 1, 3, 0));
        JsonNode closed = row(ok("/capture-panel?size=100", carla), "co-closed");
        assertThat(closed.at("/completeness/status").asText()).isEqualTo("MISSING");
        assertThat(closed.at("/completeness/text").asText()).isEqualTo("Faltam 3 NF-e emitidas em nov/2026, segundo o SIEG");
        if (Boolean.getBoolean("qa.december")) {
            assertThat(closed.at("/channels/SIEG/issued/previousMonth/present").asInt()).isEqualTo(7);
        } else {
            System.out.println("QA-CLOSED sem linha de dezembro: channels.SIEG.issued=" + closed.at("/channels/SIEG/issued"));
        }
        clock.set(NOW);

        // CA-03: o NSU grava as 2 notas e a tela reabre completa, sem nova volta da fila
        notes(ids.get("co-origins"), "NFE", "RECIPIENT", 2, "SIEG", "NSU", LocalDateTime.of(2026, 11, 20, 12, 0));
        JsonNode reopened = row(ok("/capture-panel?size=100", carla), "co-origins");
        assertThat(reopened.at("/completeness/status").asText()).isEqualTo("COMPLETE");
        assertThat(reopened.get("status").asText()).isIn("EM_DIA", "ATRASADA");
        // memoria de calculo impressa para a conferencia manual
        System.out.println("QA-MEMORIA co-p4: " + matrix(ok("/capture-panel/companies/" + ids.get("co-p4"), carla), "NFE", "ISSUED", "2026-11"));
        System.out.println("QA-MEMORIA co-origins: " + matrix(ok("/capture-panel/companies/" + ids.get("co-origins"), carla), "NFE", "RECEIVED", "2026-11"));
        System.out.println("QA-MEMORIA co-stale: " + staleRow);
    }

    /**
     * Contadores (decisao de 30/11: a lista le contadores recontados por completo, ate ~5 min velhos; o detalhe conta ao vivo).
     * Com a massa da spec (inclusive as bordas de fuso): a lista pelos contadores = a lista ao vivo, empresa a empresa; nota gravada
     * aparece na lista so na rodada seguinte e no detalhe na hora; countedAt na lista, nulo no detalhe; fallbacks ao vivo:
     * chave dos contadores desligada, tabela nunca montada, carga velha (mais de 3 intervalos, com a fronteira exata) e empresa em
     * capture_count_stale.
     */
    @Test
    void countersMatchLiveAndEveryFallbackCountsLive() throws Exception {
        Assumptions.assumeFalse(Boolean.getBoolean("qa.perf"));
        seed();
        String carla = token("carla.admin");
        panel.setCompletenessEnabled(true);
        long delay = 300_000L;
        panel.setCompletenessCountersDelayMs(delay);
        try {
            // 1) tabela nunca montada: ao vivo (countedAt nulo), mesmo com a chave dos contadores ligada
            panel.setCompletenessCountersEnabled(true);
            jdbc.update("DELETE FROM capture_count_state");
            jdbc.update("DELETE FROM fiscal_document_day_counts");
            JsonNode live = ok("/capture-panel?size=100", carla);
            for (JsonNode r : live.at("/page/content")) {
                assertThat(r.at("/completeness/countedAt").isNull()).as("tabela vazia: " + r.get("companyName").asText()).isTrue();
            }
            assertThat(row(live, "co-p4").at("/channels/SIEG/issued/present").asInt()).isEqualTo(280);

            // 2) montada: a lista pelos contadores e igual a lista ao vivo (todas as empresas, os dois lados, completude)
            assertThat(counters.runOnce()).isGreaterThan(0);
            JsonNode counted = ok("/capture-panel?size=100", carla);
            for (JsonNode r : counted.at("/page/content")) {
                assertThat(r.at("/completeness/countedAt").asText()).as("countedAt na lista").endsWith("-03:00");
                JsonNode expected = rowById(live, r.get("companyId").asText());
                for (String side : List.of("received", "issued")) {
                    assertThat(r.at("/channels/SIEG/" + side + "/present").asInt()).as(r.get("companyName").asText() + " " + side)
                            .isEqualTo(expected.at("/channels/SIEG/" + side + "/present").asInt());
                    assertThat(r.at("/channels/SIEG/" + side + "/missing").asInt())
                            .isEqualTo(expected.at("/channels/SIEG/" + side + "/missing").asInt());
                }
                assertThat(r.at("/completeness/status").asText()).isEqualTo(expected.at("/completeness/status").asText());
                assertThat(r.at("/completeness/text").asText()).isEqualTo(expected.at("/completeness/text").asText());
                assertThat(r.get("status").asText()).isEqualTo(expected.get("status").asText());
            }
            assertThat(row(counted, "co-p4").at("/channels/SIEG/issued/present").asInt()).as("borda de fuso pelos contadores").isEqualTo(280);
            assertThat(row(counted, "co-mixed").at("/channels/SIEG/received/present").asInt()).isEqualTo(1420);
            assertThat(row(counted, "co-stale").at("/channels/SIEG/issued/present").asInt()).isEqualTo(117);
            assertThat(counted.at("/summary/completeness").toString()).isEqualTo(live.at("/summary/completeness").toString());

            // 3) nota gravada agora: detalhe na hora (countedAt nulo), lista so na rodada seguinte
            String p2 = ids.get("co-p2");
            notes(p2, "NFE", "ISSUER", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 20, 10, 0));
            JsonNode detail = ok("/capture-panel/companies/" + p2, carla);
            assertThat(detail.at("/channels/SIEG/issued/present").asInt()).as("detalhe ao vivo").isEqualTo(99);
            assertThat(detail.at("/completeness/countedAt").isNull()).isTrue();
            assertThat(row(ok("/capture-panel?size=100", carla), "co-p2").at("/channels/SIEG/issued/present").asInt())
                    .as("a lista ainda mostra a contagem da ultima rodada").isEqualTo(98);
            counters.runOnce();
            assertThat(row(ok("/capture-panel?size=100", carla), "co-p2").at("/channels/SIEG/issued/present").asInt()).isEqualTo(99);

            // 4) carga velha: fronteira de 3 intervalos. Adultera a tabela para saber qual dos dois caminhos respondeu.
            jdbc.update("UPDATE fiscal_document_day_counts SET total = total + 1000 WHERE company_id = ?", ids.get("co-p3"));
            jdbc.update("UPDATE capture_count_state SET built_at = ?", Timestamp.valueOf(LocalDateTime.now().minusNanos(3 * delay * 1_000_000L).plusMinutes(1)));
            JsonNode justInside = row(ok("/capture-panel?size=100", carla), "co-p3");
            assertThat(justInside.at("/channels/SIEG/issued/present").asInt()).as("carga com 3 intervalos menos 1 min: le a tabela").isEqualTo(1300);
            assertThat(justInside.at("/completeness/countedAt").isNull()).isFalse();
            jdbc.update("UPDATE capture_count_state SET built_at = ?", Timestamp.valueOf(LocalDateTime.now().minusNanos(3 * delay * 1_000_000L).minusMinutes(1)));
            JsonNode old = row(ok("/capture-panel?size=100", carla), "co-p3");
            assertThat(old.at("/channels/SIEG/issued/present").asInt()).as("carga com 3 intervalos mais 1 min: ao vivo").isEqualTo(300);
            assertThat(old.at("/completeness/countedAt").isNull()).isTrue();
            assertThat(old.at("/completeness/status").asText()).isEqualTo("COMPLETE");

            // 5) empresa em capture_count_stale: so ela ao vivo; as demais seguem pela tabela
            jdbc.update("UPDATE capture_count_state SET built_at = ?", Timestamp.valueOf(LocalDateTime.now()));
            jdbc.update("UPDATE fiscal_document_day_counts SET total = total + 1000 WHERE company_id = ?", ids.get("co-p1"));
            jdbc.update("INSERT INTO capture_count_stale (company_id, failed_at) VALUES (?, ?)",
                    ids.get("co-p3"), Timestamp.valueOf(LocalDateTime.now()));
            JsonNode mixedView = ok("/capture-panel?size=100", carla);
            assertThat(row(mixedView, "co-p3").at("/channels/SIEG/issued/present").asInt()).as("empresa stale: ao vivo").isEqualTo(300);
            assertThat(row(mixedView, "co-p3").at("/completeness/countedAt").isNull()).isTrue();
            assertThat(row(mixedView, "co-p1").at("/channels/SIEG/issued/present").asInt()).as("as outras: tabela").isEqualTo(2020);
            jdbc.update("DELETE FROM capture_count_stale");

            // 6) chave dos contadores desligada: ao vivo (tabela adulterada nao e lida)
            panel.setCompletenessCountersEnabled(false);
            JsonNode off = row(ok("/capture-panel?size=100", carla), "co-p1");
            assertThat(off.at("/channels/SIEG/issued/present").asInt()).isEqualTo(1020);
            assertThat(off.at("/completeness/countedAt").isNull()).isTrue();
        } finally {
            panel.setCompletenessCountersEnabled(false);
            panel.setCompletenessCountersDelayMs(delay);
            jdbc.update("DELETE FROM capture_count_stale");
        }
    }

    private JsonNode rowById(JsonNode view, String companyId) {
        for (JsonNode r : view.at("/page/content")) {
            if (r.get("companyId").asText().equals(companyId)) {
                return r;
            }
        }
        throw new AssertionError(companyId);
    }

    // ============================================================================================ desempenho (CT-18)

    @Test
    void performanceWithTheFullPortfolio() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("qa.perf"));
        firmA = fixed("firm-a");
        removeFirm(firmA);
        int companies = Integer.getInteger("qa.perf.companies", 306);
        int perCompany = Integer.getInteger("qa.perf.docs", 3300);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Perf')",
                firmA, Timestamp.valueOf(NOW));
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), firmA, Timestamp.valueOf(NOW));
        plan = plan(firmA, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION);
        user(firmA, "carla.admin", "ADMIN", null);
        List<String> list = new ArrayList<>();
        for (int i = 0; i < companies; i++) {
            String c = company(UUID.randomUUID().toString(), firmA, "Empresa Perf " + i, cnpj(String.format("%08d", 50000000 + i), "0001"), plan);
            list.add(c);
            counts(c, "ISSUED", perCompany / 2 + 5, 0, COUNTED, LocalDate.of(2026, 11, 29));
            counts(c, "RECEIVED", perCompany / 2 + 5, 0, COUNTED, LocalDate.of(2026, 11, 29));
            jdbc.update("INSERT INTO fiscal_xml_sync_control (id, company_id, deleted, created_by, created_date, last_attempt_at,"
                            + " received_events_checked_on, issued_events_checked_on, service_invoices_checked_on)"
                            + " VALUES (?, ?, 0, 'qa', ?, ?, ?, ?, ?)", UUID.randomUUID().toString(), c, Timestamp.valueOf(NOW),
                    Timestamp.valueOf(COUNTED), java.sql.Date.valueOf(NOW.toLocalDate()), java.sql.Date.valueOf(NOW.toLocalDate()),
                    java.sql.Date.valueOf(NOW.toLocalDate()));
        }
        jdbc.execute("DROP TABLE IF EXISTS qa_seq");
        jdbc.execute("CREATE TABLE qa_seq (n INT PRIMARY KEY)");
        jdbc.execute("SET SESSION cte_max_recursion_depth = 100000");
        jdbc.update("INSERT INTO qa_seq WITH RECURSIVE s(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM s WHERE n < ?) SELECT n FROM s",
                perCompany - 1);
        long t0 = System.nanoTime();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                + " xml_file_path, direction, company_role, status, metadata_version, issue_date)"
                + " SELECT UUID(), 0, ?, 'qa', IF(s.n % 25 = 0, 'CTE', IF(s.n % 40 = 1, 'NFCE', 'NFE')),"
                + " IF(s.n % 25 = 0, '57', IF(s.n % 40 = 1, '65', '55')), 'SIEG', c.id, 'xml/ficticio.xml',"
                + " IF(s.n % 2 = 0, 'OUTBOUND', 'INBOUND'), IF(s.n % 2 = 0, 'ISSUER', IF(s.n % 7 = 1, 'THIRD_PARTY', 'RECIPIENT')),"
                + " 'AUTHORIZED', 0, TIMESTAMPADD(MINUTE, (s.n * 13) % 40000, '2026-11-01 00:00:00')"
                + " FROM qa_seq s JOIN companies c ON c.accounting_firm_id = ?", Timestamp.valueOf(NOW), firmA);
        long docs = jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents d JOIN companies c ON c.id = d.company_id"
                + " WHERE c.accounting_firm_id = ?", Long.class, firmA);
        System.out.println("QA-PERF massa: " + companies + " empresas, " + docs + " documentos, carga " + (System.nanoTime() - t0) / 1_000_000 + " ms");
        jdbc.execute("ANALYZE TABLE fiscal_documents");
        if (Boolean.getBoolean("qa.perf.seedOnly")) {
            return;
        }
        String carla = token("carla.admin");

        // the day counters: built once by the maintenance (the backfill), then the notes of nobody change
        long built = System.nanoTime();
        panel.setCompletenessCountersEnabled(true);
        counters.runOnce();
        System.out.println("QA-PERF contadores: carga inicial " + (System.nanoTime() - built) / 1_000_000 + " ms");
        built = System.nanoTime();
        counters.runOnce();
        System.out.println("QA-PERF contadores: rodada completa seguinte " + (System.nanoTime() - built) / 1_000_000 + " ms");
        panel.setCompletenessCountersEnabled(false);
        for (String size : List.of("25", "100")) {
            for (String mode : List.of("off", "on-live", "on-counters", "on-counters-writes")) {
                boolean flag = !mode.equals("off");
                panel.setCompletenessEnabled(flag);
                panel.setCompletenessCountersEnabled(mode.startsWith("on-counters"));
                // the capture writing meanwhile: a note every 20 ms in the first qa.perf.writers companies (saved now, so they are
                // inside the margin and counted live); the same notes in the oracle are not compared here
                java.util.concurrent.atomic.AtomicBoolean writing = new java.util.concurrent.atomic.AtomicBoolean(mode.endsWith("writes"));
                Thread writer = writing.get() ? Thread.ofPlatform().start(() -> {
                    int n = 0;
                    int span = Integer.getInteger("qa.perf.writers", 30);
                    while (writing.get()) {
                        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, last_modified_date, document_type, model,"
                                + " source_system, company_id, xml_file_path, direction, company_role, status, metadata_version, issue_date)"
                                + " VALUES (?, 0, ?, 'qa', ?, 'NFE', '55', 'SIEG', ?, 'x.xml', 'OUTBOUND', 'ISSUER', 'AUTHORIZED', 0, ?)",
                                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), Timestamp.valueOf(LocalDateTime.now()),
                                list.get(n++ % span), Timestamp.valueOf(LocalDateTime.of(2026, 11, 10, 10, 0)));
                        try {
                            Thread.sleep(20);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }) : null;
                ok("/capture-panel?size=" + size, carla); // aquecimento
                ok("/capture-panel?size=" + size, carla);
                List<Long> times = new ArrayList<>();
                long selects = -1;
                for (int i = 0; i < Integer.getInteger("qa.perf.runs", 30); i++) {
                    long before = comSelect();
                    long s = System.nanoTime();
                    ok("/capture-panel?size=" + size, carla);
                    times.add((System.nanoTime() - s) / 1_000_000);
                    if (i == 0) {
                        selects = comSelect() - before;
                    }
                }
                writing.set(false);
                if (writer != null) {
                    writer.join();
                }
                java.util.Collections.sort(times);
                System.out.println("QA-PERF lista size=" + size + " mode=" + mode + " p50=" + times.get(times.size() / 2) + "ms p95=" + times.get((int) (times.size() * 0.95) - 1)
                        + "ms max=" + times.get(times.size() - 1) + "ms selects=" + selects);
            }
        }
        panel.setCompletenessEnabled(true);
        panel.setCompletenessCountersEnabled(true);
        for (boolean few : List.of(true, false)) {
            // number of SELECTs: a page of 3 and a page of 100 (the same scope: every company is evaluated; the page limit is 100)
            long before = comSelect();
            ok("/capture-panel?size=" + (few ? "3" : "100"), carla);
            System.out.println("QA-PERF selects size=" + (few ? 3 : 100) + ": " + (comSelect() - before));
        }
        String one = list.get(0);
        List<Long> det = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            long s = System.nanoTime();
            ok("/capture-panel/companies/" + one, carla);
            det.add((System.nanoTime() - s) / 1_000_000);
        }
        java.util.Collections.sort(det);
        System.out.println("QA-PERF detalhe p50=" + det.get(9) + "ms p95=" + det.get(18) + "ms");
        for (Map<String, Object> plan : jdbc.queryForList("EXPLAIN SELECT d.company_role, COUNT(*) FROM fiscal_documents d"
                + " WHERE d.company_id = ? AND d.document_type IN ('NFE','NFCE','CTE','NFSE') AND d.deleted = 0"
                + " AND d.issue_date >= '2026-10-31 21:00:00' AND d.issue_date < '2026-11-29 21:00:00' GROUP BY d.company_role", one)) {
            System.out.println("QA-PERF explain key=" + plan.get("key") + " extra=" + plan.get("Extra") + " rows=" + plan.get("rows"));
        }
        jdbc.execute("DROP TABLE IF EXISTS qa_seq");
        if (!KEEP) {
            removeFirm(firmA);
        }
    }

    private long comSelect() {
        return Long.parseLong(String.valueOf(jdbc.queryForMap("SHOW GLOBAL STATUS LIKE 'Com_select'").get("Value")));
    }

    // ============================================================================================ massa

    private void seed() {
        // escritorios
        firm(firmA, "Escritorio Exemplo QA", "ACTIVE");
        firm(firmB, "Escritorio Beta QA", "BLOCKED");
        firm(firmC, "Escritorio Gama QA", "ACTIVE");
        firm(firmD, "Escritorio Delta QA", "ACTIVE");
        firm(PLATFORM_FIRM, "CS Hub QA", null);
        plan = plan(firmA, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION);
        String planB = plan(firmB, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION);
        String planC = plan(firmC, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION);
        String planD = plan(firmD, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION);
        user(PLATFORM_FIRM, "csadmin", "ADMIN", null);
        String carla = user(firmA, "carla.admin", "ADMIN", null);
        String ana = user(firmA, "ana.fiscal", "EMPLOYEE", "FISCAL");
        user(firmA, "davi.gestao", "EMPLOYEE", "MANAGEMENT");
        user(firmB, "admin.beta", "ADMIN", null);
        user(firmC, "admin.gama", "ADMIN", null);
        user(firmD, "admin.delta", "ADMIN", null);
        assertThat(carla).isNotNull();

        LocalDateTime d15 = LocalDateTime.of(2026, 11, 15, 10, 0);
        // CA-16: 1.020/1.000, 98/100, 300/300 e 280/300 (emitidas presentes / SIEG) com imported_total 0, 0, 0 e 2
        String p1 = co("co-p1", firmA, "Empresa P1 Exemplo Ltda", plan, 0, 0, 1000, 0);
        notes(p1, "NFE", "ISSUER", 1020, "SIEG", "NSU", d15);
        jdbc.update("UPDATE capture_period_counts SET stored_any_source_total = 1 WHERE company_id = ? AND side = 'ISSUED'", p1);
        String p2 = co("co-p2", firmA, "Empresa P2 Exemplo Ltda", plan, 0, 0, 100, 0);
        notes(p2, "NFE", "ISSUER", 98, "SIEG", "NSU", d15);
        String p3 = co("co-p3", firmA, "Empresa P3 Exemplo Ltda", plan, 0, 0, 300, 0);
        notes(p3, "NFE", "ISSUER", 300, "SIEG", "NSU", d15);
        String p4 = co("co-p4", firmA, "Empresa P4 Exemplo Ltda", plan, 0, 0, 300, 2);
        notes(p4, "NFE", "ISSUER", 278, "SIEG", "NSU", d15);
        notes(p4, "NFE", "ISSUER", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 29, 20, 59));
        notes(p4, "NFE", "ISSUER", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 29, 20, 59, 30));
        notes(p4, "NFE", "ISSUER", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 29, 21, 0));
        notes(p4, "NFE", "ISSUER", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 30, 21, 30));
        portfolio(ana, p1);
        portfolio(ana, p2);
        // CA-18: lado misturado
        String mixed = co("co-mixed", firmA, "Empresa Mista Exemplo Ltda", plan, 1420, 0, 1400, 0);
        notes(mixed, "NFE", "ISSUER", 1400, "SIEG", "NSU", d15);
        notes(mixed, "NFE", "RECIPIENT", 1420, "SIEG", "NSU", d15);
        notes(mixed, "NFCE", "ISSUER", 10, "SIEG", "NSU", d15);
        jdbc.update("UPDATE capture_period_counts SET stored_any_source_total = 2830 WHERE company_id = ?", mixed);
        // CA-19: SIEG contado em 27/11 (117), janela ate 29/11, 117 notas ate 27/11 e 15 em 28-29/11
        String stale = co("co-stale", firmA, "Empresa Velha Exemplo Ltda", plan, 0, 0, 117, 117);
        jdbc.update("UPDATE capture_period_counts SET provider_counted_at = ? WHERE company_id = ?", Timestamp.valueOf(LocalDateTime.of(2026, 11, 27, 10, 0)), stale);
        notes(stale, "NFE", "ISSUER", 117, "SIEG", "NSU", LocalDateTime.of(2026, 11, 20, 10, 0));
        notes(stale, "NFE", "ISSUER", 8, "SIEG", "NSU", LocalDateTime.of(2026, 11, 28, 10, 0));
        notes(stale, "NFE", "ISSUER", 7, "SIEG", "NSU", LocalDateTime.of(2026, 11, 29, 10, 0));
        // CT-02 + CA-20: 150 periodo + 2.350 NSU (40 tambem SEFAZ) = 2.500; SIEG 2.502; 60 THIRD_PARTY
        String origins = co("co-origins", firmA, "Empresa Origens Exemplo Ltda", plan, 2502, 150, 0, 0);
        notes(origins, "NFE", "RECIPIENT", 150, "SIEG", "PERIOD", LocalDateTime.of(2026, 11, 5, 10, 0));
        List<String> nsu = notes(origins, "NFE", "RECIPIENT", 2350, "SIEG", "NSU", LocalDateTime.of(2026, 11, 6, 10, 0));
        for (int i = 0; i < 40; i++) {
            source(nsu.get(i), origins, "SEFAZ_DFE", "CURSOR");
        }
        notes(origins, "NFE", "THIRD_PARTY", 60, "SEFAZ_DFE", "CURSOR", LocalDateTime.of(2026, 11, 7, 10, 0));
        // CA-15: empresa sem SIEG (sem plano) com 40 NF-e
        String nosieg = company("co-nosieg", firmA, "Empresa Sem SIEG Exemplo Ltda", null);
        notes(nosieg, "NFE", "RECIPIENT", 40, "UPLOAD", "NONE", LocalDateTime.of(2026, 11, 10, 10, 0));
        // CA-14: novembro fechado sem janela, 10 no SIEG e 7 no Taxify (so vale com o relogio em 01/12)
        String closed = co("co-closed", firmA, "Empresa Fechada Exemplo Ltda", plan, 0, 0, 0, 0);
        jdbc.update("UPDATE capture_period_counts SET window_start = NULL, window_end = NULL, provider_total = 10, closed_at = ?,"
                        + " provider_counted_at = ?, imported_counted_at = ? WHERE company_id = ? AND side = 'ISSUED' AND document_type = 'NFE'",
                Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 2, 0)), Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 2, 0)),
                Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 2, 0)), closed);
        jdbc.update("UPDATE capture_period_counts SET window_start = NULL, window_end = NULL, closed_at = ?, provider_counted_at = ?"
                        + " WHERE company_id = ? AND side = 'RECEIVED' AND document_type = 'NFE'",
                Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 2, 0)), Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 2, 0)), closed);
        if (Boolean.getBoolean("qa.december")) {
            for (String side : List.of("ISSUED", "RECEIVED")) {
                jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                                + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by,"
                                + " created_date, deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-12', '2026-12-01', '2026-12-01', 0, ?, 0, ?, 'qa', ?, 0)",
                        UUID.randomUUID().toString(), closed, side, Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 2, 0)),
                        Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 2, 0)), Timestamp.valueOf(NOW));
            }
        }
        notes(closed, "NFE", "ISSUER", 7, "SIEG", "NSU", LocalDateTime.of(2026, 11, 30, 20, 0));
        // escritorio B bloqueado: faltam 4
        String blocked = co("co-blocked", firmB, "Empresa Bloqueada Exemplo Ltda", planB, 5, 0, 0, 0);
        notes(blocked, "NFE", "RECIPIENT", 1, "SIEG", "NSU", d15);
        // escritorio C: lacuna de NSU, empresa completa
        String gap = co("co-gap", firmC, "Empresa Lacuna Exemplo Ltda", planC, 2, 0, 0, 0);
        notes(gap, "NFE", "RECIPIENT", 2, "SIEG", "NSU", d15);
        providerRepository.upsert(UUID.fromString(firmC), "SIEG", "NSU", true, LocalDate.of(2026, 11, 1), null, "qa", NOW);
        CaptureStreamRepository.Stream stream = streamRepository.ensureFirmStream(UUID.fromString(firmC), "SIEG", "NSU",
                NOW.atZone(java.time.ZoneId.of("America/Recife")).toInstant());
        jdbc.update("UPDATE capture_stream SET gap_from = 1200, gap_to = 1210 WHERE id = ?", stream.id());
        // escritorio D: uma empresa
        String delta = co("co-delta", firmD, "Empresa Delta Exemplo Ltda", planD, 1, 0, 0, 0);
        notes(delta, "NFE", "RECIPIENT", 1, "SIEG", "NSU", d15);
    }

    private String co(String key, String firm, String name, String plan, int recvTotal, int recvImported, int issTotal, int issImported) {
        String c = company(key, firm, name, plan);
        jdbc.update("INSERT INTO fiscal_xml_sync_control (id, company_id, deleted, created_by, created_date, last_attempt_at,"
                        + " received_events_checked_on, issued_events_checked_on, service_invoices_checked_on)"
                        + " VALUES (?, ?, 0, 'qa', ?, ?, ?, ?, ?)", UUID.randomUUID().toString(), c, Timestamp.valueOf(NOW),
                Timestamp.valueOf(COUNTED), java.sql.Date.valueOf(NOW.toLocalDate()), java.sql.Date.valueOf(NOW.toLocalDate()),
                java.sql.Date.valueOf(NOW.toLocalDate()));
        counts(c, "RECEIVED", recvTotal, recvImported, COUNTED, LocalDate.of(2026, 11, 29));
        counts(c, "ISSUED", issTotal, issImported, COUNTED, LocalDate.of(2026, 11, 29));
        return c;
    }

    private void counts(String company, String side, int total, int imported, LocalDateTime countedAt, LocalDate windowEnd) {
        jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                        + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by,"
                        + " created_date, deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-11', ?, ?, ?, ?, ?, ?, 'qa', ?, 0)",
                UUID.randomUUID().toString(), company, side, java.sql.Date.valueOf(LocalDate.of(2026, 11, 1)),
                java.sql.Date.valueOf(windowEnd), total, Timestamp.valueOf(countedAt), imported, Timestamp.valueOf(countedAt),
                Timestamp.valueOf(NOW));
    }

    private List<String> notes(String company, String type, String role, int count, String source, String mode, LocalDateTime at) {
        List<Object[]> docs = new ArrayList<>();
        List<Object[]> sources = new ArrayList<>();
        List<String> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = UUID.randomUUID().toString();
            out.add(id);
            docs.add(new Object[]{id, Timestamp.valueOf(NOW), type, "NFCE".equals(type) ? "65" : "CTE".equals(type) ? "57" : "55",
                    source, company, "ISSUER".equals(role) ? "OUTBOUND" : "INBOUND", role, Timestamp.valueOf(at)});
            sources.add(new Object[]{UUID.randomUUID().toString(), id, company, source, mode, Timestamp.valueOf(at), Timestamp.valueOf(at)});
        }
        jdbc.batchUpdate("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system,"
                + " company_id, xml_file_path, direction, company_role, status, metadata_version, issue_date)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, 'xml/ficticio.xml', ?, ?, 'AUTHORIZED', 0, ?)", docs);
        jdbc.batchUpdate("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at,"
                + " last_seen_at) VALUES (?, ?, ?, ?, ?, ?, ?)", sources);
        return out;
    }

    private void source(String document, String company, String source, String mode) {
        jdbc.update("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at,"
                        + " last_seen_at) VALUES (?, ?, ?, ?, ?, ?, ?)", UUID.randomUUID().toString(), document, company, source, mode,
                Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
    }

    private String fixed(String name) {
        return UUID.nameUUIDFromBytes(("qacmp:" + name).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void firm(String id, String name, String status) {
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now, name);
        if (status != null) {
            jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                    + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, status, now);
        }
    }

    private String plan(String firm, PlanServiceEnum... services) {
        String id = fixed("plan-" + firm);
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano Teste', ?)",
                id, Timestamp.valueOf(NOW), firm);
        for (PlanServiceEnum service : services) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    private String company(String key, String firm, String name, String plan) {
        String id = fixed(key);
        ids.put(key, id);
        return company(id, firm, name, cnpj(String.format("%08d", Math.abs(key.hashCode()) % 100000000), "0001"), plan);
    }

    private String company(String id, String firm, String name, String cnpj, String plan) {
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE')", id, now, firm, document, name);
        if (plan != null) {
            jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                            + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                    java.sql.Date.valueOf(LocalDate.of(2026, 1, 1)), java.sql.Date.valueOf(LocalDate.of(2027, 12, 31)), id, plan);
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
            for (String table : List.of("fiscal_xml_sync_control", "sefaz_dist_control", "company_certificates", "fiscal_document_sources",
                    "fiscal_documents", "fiscal_document_day_counts", "capture_count_stale", "capture_period_counts", "subscriptions", "users_companies", "capture_stage_status")) {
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

    // ============================================================================================ HTTP e utilitarios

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

    private List<String> idsOf(JsonNode panelView) {
        List<String> out = new ArrayList<>();
        panelView.at("/page/content").forEach(r -> out.add(r.get("companyId").asText()));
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

    private static JsonNode matrix(JsonNode detail, String type, String side, String month) {
        for (JsonNode r : detail.at("/completeness/rows")) {
            if (r.get("type").asText().equals(type) && r.get("side").asText().equals(side) && r.get("month").asText().equals(month)) {
                return r;
            }
        }
        throw new AssertionError("sem linha " + type + " " + side + " " + month + ": " + detail.at("/completeness/rows"));
    }

    /** Resposta sem nulos e com chaves ordenadas, para comparar com o master (que nao tem os campos novos). */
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
