package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import br.com.cshub.taxify.service.capture.nsu.FakeCursorProvider;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.NsuXmls;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.io.ByteArrayOutputStream;
import br.com.cshub.taxify.support.IntegrationTest;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.E2;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The NSU by real HTTP (Q-NSU-1 and Q-NSU-3 in part), with a fake SIEG and the local MySQL: 404 outside the portfolio
 * and of another firm on every new route (CA-NSU-12, 39), "Sincronizar agora" with the NSU on (CA-NSU-25 to 27), the
 * same NFC-e by the three origins counted once (CA-NSU-32) and the new acceptance of the terms (NSU-RN-38). Fictitious
 * data (@exemplo.test, fictitious CNPJs), deleted at the end.
 */
@IntegrationTest
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "taxify.saas.purge-enabled=false", "taxify.saas.trial-notice-enabled=false", "taxify.saas.access-enabled=false",
        "taxify.pendency-alerts.enabled=false", "taxify.password.reset-purge-enabled=false",
        "taxify.capture-priority.purge-enabled=false",
        "fiscal-xml.sync.storage-path=target/nsu-http-xml",
        "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-", "fiscal-xml.sync.reference-date=2026-11-27",
        "fiscal-xml.rectification.enabled=false", "fiscal-xml.purge.enabled=false",
        "sefaz.dist.enabled=false", "nfse.adn.enabled=false", "audit.enabled=false", "pendencies.enabled=false",
        "acessorias.sync-enabled=false", "billing.sync-enabled=false", "efisco.sync.enabled=false",
        "efisco.certidao.enabled=false", "taxify.cte.link-enabled=false", "taxify.cte.reparse-enabled=false",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "spring.datasource.hikari.maximum-pool-size=8"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NsuQaHttpTest {

    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final Random RANDOM = new Random();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 27, 10, 0);
    private static final String ISSUED = "2026-11-10T10:00:00-03:00";

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock nsuHttpClock() {
            return new MutableClock(NOW);
        }

        @Bean
        @Primary
        FakeCursorProvider nsuHttpSieg() {
            return new FakeCursorProvider();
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
    private FakeCursorProvider sieg;
    @Autowired
    private NsuModeService modeService;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @Autowired
    private FiscalXmlIntegrationService ingestion;
    @Autowired
    private FirmIntegrationService firmIntegrationService;
    @Autowired
    private AccountingFirmRepository firmRepository;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private SaasProperties saasProperties;
    @Autowired
    private CapturePriorityProperties priorityProperties;
    @Autowired
    private FiscalXmlSyncProperties syncProperties;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String prefix = "qansu" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    private final List<String> firms = new ArrayList<>();
    private String firmA;
    private String firmB;
    private String a1;
    private String a2;
    private String b1;

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }

        String code() {
            JsonNode body = body();
            return body.has("code") ? body.get("code").asText() : null;
        }
    }

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        clock.set(NOW);
        sieg.reset();
        priorityProperties.setEnabled(true);
        syncProperties.setEnabled(true);
        firmA = firm("Escritorio NSU Alfa");
        firmB = firm("Escritorio NSU Beta");
        String planA = plan(firmA);
        a1 = company(firmA, "Varejo Ficticio Um", E1, planA);
        a2 = company(firmA, "Varejo Ficticio Dois", E2, planA);
        b1 = company(firmB, "Outro Escritorio Ltda", NsuXmls.E3, plan(firmB));
        user(firmA, "carla.admin", "ADMIN", null);
        String ana = user(firmA, "ana.fiscal", "EMPLOYEE", "FISCAL");
        user(firmB, "bia.admin", "ADMIN", null);
        jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'MEMBER', 0, ?, 'qa')", ana, a1, Timestamp.valueOf(NOW));
        AccountingFirm firm = firmRepository.findById(UUID.fromString(firmA)).orElseThrow();
        FirmIntegration integration = new FirmIntegration(firm, IntegrationType.SIEG);
        integration.setApiKey("chave-sieg-ficticia-http");
        firmIntegrationService.save(integration);
    }

    @AfterEach
    void tearDown() {
        saasProperties.setTermsReacceptEnabled(false);
        for (String firm : firms) {
            removeFirm(firm);
        }
        firms.clear();
    }

    // ------------------------------------------------------------------ CA-NSU-12, 39: 404 outside

    @Test
    void everyNewRouteAnswers404OutsideThePortfolioAndForAnotherFirm() throws Exception {
        ingestion.importManual(a2, NsuXmls.cte("57", E2, OUTSIDER, OUTSIDER, "0", null, ISSUED, 11, List.of()));
        ingestion.importManual(a2, NsuXmls.nfe(E2, OUTSIDER, ISSUED, 12));
        String cteOfA2 = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND document_type = 'CTE'",
                String.class, a2);
        String noteOfA2 = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND document_type = 'NFE'",
                String.class, a2);
        List<String> outside = List.of(
                "/capture-panel/nsu-comparison?period=2026-11&companyId=" + a2,
                "/capture-panel/nsu-comparison/keys?period=2026-11&companyId=" + a2,
                "/capture-panel/period-requests?companyId=" + a2,
                "/transport-documents?companyId=" + a2 + "&issuedFrom=2026-11-01&issuedTo=2026-11-30",
                "/transport-documents/" + cteOfA2,
                "/integrations/xmls/" + noteOfA2 + "/transport-documents");
        String ana = token("ana.fiscal");
        String bia = token("bia.admin");
        for (String path : outside) {
            assertThat(call("GET", path, ana, null).status()).as("FISCAL outside the portfolio: " + path).isEqualTo(404);
            assertThat(call("GET", path, bia, null).status()).as("another firm: " + path).isEqualTo(404);
        }
        // the same routes inside answer
        String carla = token("carla.admin");
        for (String path : outside) {
            assertThat(call("GET", path, carla, null).status()).as("the firm's ADMIN: " + path).isEqualTo(200);
        }
        assertThat(call("GET", "/capture-panel/nsu-comparison?period=2026-11&companyId=" + a1, ana, null).status()).isEqualTo(200);
        // the period queue names the company of each row (from the companies of the scope, no query per row)
        jdbc.update("INSERT INTO recovery_tasks (id, accounting_firm_id, scope_id, company_id, source, period_start, period_end,"
                + " page_cursor, status, attempts, created_date, deleted, created_by, origin, provider_key)"
                + " VALUES (?, ?, ?, ?, 'SIEG_NFE_RECEIVED', '2026-10-01', '2026-10-31', 0, 'PENDING', 0, ?, 0, 'qa', 'MANUAL_PERIOD', 'SIEG')",
                UUID.randomUUID().toString(), firmA, a1, a1, Timestamp.valueOf(NOW));
        JsonNode queue = call("GET", "/capture-panel/period-requests?companyId=" + a1, ana, null).body();
        assertThat(queue.at("/content/0/companyName").asText()).isEqualTo("Varejo Ficticio Um");
        assertThat(queue.at("/content/0/origin").asText()).isEqualTo("MANUAL_PERIOD");
        // CA-NSU-36's validation and the comparison's own code
        Resp invalid = call("GET", "/capture-panel/nsu-comparison?period=novembro", carla, null);
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.code()).isEqualTo("error.capture.filter.invalid");
        assertThat(invalid.body().get("invalidField").asText()).isEqualTo("period");
    }

    // ------------------------------------------------------------------ CA-NSU-25 to 27: Sincronizar agora

    @Test
    void syncNowWithTheNsuOnResolvesQueuesOrSaysBusy() throws Exception {
        modeService.configure(UUID.fromString(firmA), RetrievalMode.NSU, null, "qa");
        String stream = streamRepository.ensureFirmStream(UUID.fromString(firmA), "SIEG", "NSU", Instant.now()).id();
        jdbc.update("UPDATE capture_stream SET cursor_value = 0 WHERE id = ?", stream);
        sieg.first = 1;
        sieg.last = 3;
        sieg.documents.put(1L, NsuXmls.nfe(E1, OUTSIDER, ISSUED, 1));
        sieg.documents.put(2L, NsuXmls.nfe(E1, OUTSIDER, ISSUED, 2));
        sieg.documents.put(3L, NsuXmls.nfe(OUTSIDER, E1, ISSUED, 3));
        counts(a1, "ISSUED", 2, NOW.minusMinutes(20));
        counts(a1, "RECEIVED", 1, NOW.minusMinutes(20));
        String carla = token("carla.admin");

        // 200: the cycle brought what SIEG counts on both sides - nothing queued
        Resp resolved = call("POST", "/capture-panel/companies/" + a1 + "/sync-now", carla, null);
        assertThat(resolved.status()).as(resolved.raw()).isEqualTo(200);
        assertThat(resolved.body().get("outcome").asText()).isEqualTo("RESOLVED_BY_NSU");
        assertThat(resolved.body().at("/nsu/status").asText()).isEqualTo("DONE");
        assertThat(resolved.body().at("/nsu/storedNew").asInt()).isEqualTo(3);
        assertThat(resolved.body().get("requestId").isNull()).isTrue();
        assertThat(priorityRequests()).isZero();

        // 202 MISSING: SIEG counts one more received note than it delivered
        counts(a1, "RECEIVED", 2, NOW.minusMinutes(20));
        clock.set(NOW.plusMinutes(1));
        Resp missing = call("POST", "/capture-panel/companies/" + a1 + "/sync-now", carla, null);
        assertThat(missing.status()).as(missing.raw()).isEqualTo(202);
        assertThat(missing.body().get("reason").asText()).isEqualTo("MISSING");
        assertThat(missing.body().get("requestId").isNull()).isFalse();
        assertThat(priorityRequests()).isEqualTo(1);

        // 202 COUNT_STALE: the count is 3 h old
        jdbc.update("DELETE FROM capture_priority_requests WHERE company_id = ?", a1);
        counts(a1, "RECEIVED", 1, NOW.minusHours(3));
        clock.set(NOW.plusMinutes(2));
        Resp stale = call("POST", "/capture-panel/companies/" + a1 + "/sync-now", carla, null);
        assertThat(stale.status()).as(stale.raw()).isEqualTo(202);
        assertThat(stale.body().get("reason").asText()).isEqualTo("COUNT_STALE");

        // 202 NSU_UNAVAILABLE: the SIEG is down
        jdbc.update("DELETE FROM capture_priority_requests WHERE company_id = ?", a1);
        counts(a1, "RECEIVED", 1, NOW.minusMinutes(20));
        sieg.failing = CaptureStreamCode.PROVIDER_UNAVAILABLE;
        clock.set(NOW.plusMinutes(3));
        Resp down = call("POST", "/capture-panel/companies/" + a1 + "/sync-now", carla, null);
        assertThat(down.status()).as(down.raw()).isEqualTo(202);
        assertThat(down.body().get("reason").asText()).isEqualTo("NSU_UNAVAILABLE");
        assertThat(down.body().at("/nsu/status").asText()).isEqualTo("FAILED");
        sieg.failing = null;

        // BUSY: the cron holds the stream - the decision goes on by the counts (all there: resolved)
        jdbc.update("DELETE FROM capture_priority_requests WHERE company_id = ?", a1);
        clock.set(NOW.plusMinutes(4));
        jdbc.update("UPDATE capture_stream SET lease_owner = 'cron-da-outra-instancia', lease_until = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).plusMinutes(4)), stream);
        Resp busy = call("POST", "/capture-panel/companies/" + a1 + "/sync-now", carla, null);
        assertThat(busy.body().at("/nsu/status").asText()).as(busy.raw()).isEqualTo("BUSY");
        assertThat(busy.status()).isEqualTo(200);
    }

    /** CT-NSU-23 with a retailer: the NFC-e the NSU brings never cover an NF-e SIEG counts and did not deliver. */
    @Test
    void syncNowOfARetailerCountsOnlyTheNfeAgainstTheNfeCount() throws Exception {
        modeService.configure(UUID.fromString(firmA), RetrievalMode.NSU, null, "qa");
        String stream = streamRepository.ensureFirmStream(UUID.fromString(firmA), "SIEG", "NSU", Instant.now()).id();
        jdbc.update("UPDATE capture_stream SET cursor_value = 0 WHERE id = ?", stream);
        sieg.first = 1;
        sieg.last = 3;
        sieg.documents.put(1L, NsuXmls.nfe(E1, OUTSIDER, ISSUED, 21));
        sieg.documents.put(2L, NsuXmls.nfe("65", E1, null, ISSUED, 22, "5102", "10.00"));
        sieg.documents.put(3L, NsuXmls.nfe("65", E1, null, ISSUED, 23, "5102", "10.00"));
        counts(a1, "ISSUED", 2, NOW.minusMinutes(20));
        counts(a1, "RECEIVED", 0, NOW.minusMinutes(20));

        Resp answer = call("POST", "/capture-panel/companies/" + a1 + "/sync-now", token("carla.admin"), null);

        assertThat(answer.status()).as(answer.raw()).isEqualTo(202);
        assertThat(answer.body().get("reason").asText()).isEqualTo("MISSING");
        for (JsonNode side : answer.body().get("sides")) {
            if ("ISSUED".equals(side.get("side").asText())) {
                assertThat(side.get("delivered").asInt()).isEqualTo(1);
                assertThat(side.get("missing").asInt()).isEqualTo(1);
            }
        }
    }

    /** CT-NSU-32 by HTTP: the same XML uploaded four times at once - one row, no 500, no key in the log. */
    @Test
    void simultaneousUploadsOfTheSameKeyStoreItOnceWithoutAnError() throws Exception {
        byte[] xml = NsuXmls.nfe(E1, OUTSIDER, ISSUED, 31);
        String key = NsuXmls.key(E1, "2611", "55", 31);
        String carla = token("carla.admin");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        logs.start();
        root.addAppender(logs);
        try {
            List<Future<Resp>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                calls.add(pool.submit(() -> {
                    start.await();
                    return upload(a1, xml, carla);
                }));
            }
            start.countDown();
            int stored = 0;
            int duplicated = 0;
            for (Future<Resp> call : calls) {
                Resp r = call.get();
                assertThat(r.status()).as(r.raw()).isEqualTo(200);
                stored += r.body().get("totalPersistedNew").asInt();
                duplicated += r.body().get("totalDuplicatedSkipped").asInt();
            }
            assertThat(stored).isEqualTo(1);
            assertThat(duplicated).isEqualTo(3);
        } finally {
            pool.shutdownNow();
            root.detachAppender(logs);
        }
        // no line of the race carries the key or the CNPJ (Hibernate's SQL error lines are off; ours log codes only)
        for (ILoggingEvent event : logs.list) {
            String line = event.getFormattedMessage() + (event.getThrowableProxy() == null ? ""
                    : " " + event.getThrowableProxy().getMessage());
            assertThat(line).as(event.getLoggerName()).doesNotContain(key).doesNotContain(E1);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ? AND access_key = ?",
                Integer.class, a1, key)).isEqualTo(1);
    }

    private Resp upload(String company, byte[] xml, String token) throws Exception {
        String boundary = "----nsuqa" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"companyId\"\r\n\r\n" + company + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"nota.xml\"\r\n"
                + "Content-Type: application/xml\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(xml);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/integrations/xmls/importar"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(response.statusCode(), response.body(), json);
    }

    // ------------------------------------------------------------------ CA-NSU-32: one NFC-e, three origins, counted once

    @Test
    void theSameNfceByUploadNsuAndPeriodIsOneRowWithThreeOriginsAndCountsOnce() throws Exception {
        jdbc.update("UPDATE companies SET tax_regime_type = 'SIMPLES_NACIONAL' WHERE id = ?", a1);
        byte[] nfce = NsuXmls.nfe("65", E1, null, ISSUED, 77, "5102", "100.00");
        String key = NsuXmls.key(E1, "2611", "65", 77);
        ingestion.importManual(a1, nfce);
        String carla = token("carla.admin");
        BigDecimal before = revenue(carla);

        Company company = companyRepository.findById(UUID.fromString(a1)).orElseThrow();
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> ingestion.ingestCaptured(company, List.of(nfce), DocumentSourceKey.SIEG,
                RetrievalMode.NSU));
        transaction.executeWithoutResult(status -> ingestion.ingestCaptured(company, List.of(nfce), DocumentSourceKey.SIEG,
                RetrievalMode.PERIOD));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ? AND access_key = ?",
                Integer.class, a1, key)).isEqualTo(1);
        List<String> origins = jdbc.queryForList("SELECT CONCAT(s.source, '/', s.retrieval_mode) FROM fiscal_document_sources s"
                + " JOIN fiscal_documents d ON d.id = s.document_id WHERE d.company_id = ? AND d.access_key = ? ORDER BY 1",
                String.class, a1, key);
        assertThat(origins).containsExactly("SIEG/NSU", "SIEG/PERIOD", "UPLOAD/NONE");
        assertThat(revenue(carla)).isEqualByComparingTo(before).isEqualByComparingTo("100.00");
    }

    // ------------------------------------------------------------------ NSU-RN-38: the new acceptance of the terms

    @Test
    void theNewTermsHoldTheFirmUntilItsAdminAccepts() throws Exception {
        String version = "2026-12-" + prefix;
        saasProperties.setTermsVersion(version);
        saasProperties.setTermsReacceptEnabled(true);
        String ana = token("ana.fiscal");
        String carla = token("carla.admin");

        Resp held = call("GET", "/capture-panel/period-requests", ana, null);
        assertThat(held.status()).isEqualTo(403);
        assertThat(held.code()).isEqualTo("error.terms.acceptance.required");
        assertThat(held.body().get("termsVersion").asText()).isEqualTo(version);
        assertThat(held.body().get("canAccept").asBoolean()).isFalse();
        assertThat(call("GET", "/capture-panel/period-requests", carla, null).body().get("canAccept").asBoolean()).isTrue();
        // always allowed: the access situation and the acceptance itself
        assertThat(call("GET", "/firm-access", ana, null).status()).isEqualTo(200);
        Resp situation = call("GET", "/terms-acceptance", ana, null);
        assertThat(situation.status()).isEqualTo(200);
        assertThat(situation.body().get("required").asBoolean()).isTrue();

        assertThat(call("POST", "/terms-acceptance", ana, "{\"termsVersion\":\"" + version + "\"}").status()).isEqualTo(403);
        Resp old = call("POST", "/terms-acceptance", carla, "{\"termsVersion\":\"2020-01\"}");
        assertThat(old.status()).isEqualTo(409);
        assertThat(old.code()).isEqualTo("error.terms.acceptance.version.mismatch");
        Resp accepted = call("POST", "/terms-acceptance", carla, "{\"termsVersion\":\"" + version + "\"}");
        assertThat(accepted.status()).as(accepted.raw()).isEqualTo(200);
        assertThat(accepted.body().get("required").asBoolean()).isFalse();

        assertThat(call("GET", "/capture-panel/period-requests", ana, null).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM terms_acceptances WHERE accounting_firm_id = ? AND terms_version = ?",
                Integer.class, firmA, version)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ helpers

    private BigDecimal revenue(String token) throws Exception {
        Resp assessment = call("GET", "/fiscal/apuracao/" + a1 + "?month=2026-11", token, null);
        assertThat(assessment.status()).as(assessment.raw()).isEqualTo(200);
        return new BigDecimal(assessment.body().at("/revenue/net").asText());
    }

    private int priorityRequests() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM capture_priority_requests WHERE company_id = ?", Integer.class, a1);
    }

    private void counts(String company, String side, int providerTotal, LocalDateTime countedAt) {
        jdbc.update("DELETE FROM capture_period_counts WHERE company_id = ? AND side = ?", company, side);
        jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                        + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by,"
                        + " created_date, deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-11', '2026-11-01', '2026-11-27', ?, ?, 0, ?,"
                        + " 'qa', ?, 0)", UUID.randomUUID().toString(), company, side, providerTotal, Timestamp.valueOf(countedAt),
                Timestamp.valueOf(countedAt), Timestamp.valueOf(NOW));
    }

    private Resp call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(response.statusCode(), response.body(), json);
    }

    private String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((prefix + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1/auth"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as("login " + login + ": " + response.body()).isEqualTo(200);
        return json.readTree(response.body()).get("token").asText();
    }

    private String firm(String name) {
        String id = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', ?)", id, now,
                name + " " + prefix);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), id, now);
        firms.add(id);
        return id;
    }

    private String plan(String firm) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano NSU', ?)",
                id, Timestamp.valueOf(NOW), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", id);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'SIEG_INTEGRATION')", id);
        return id;
    }

    private String company(String firm, String name, String cnpj, String plan) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW.minusDays(90));
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')",
                document, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE')", id, now, firm, document, name);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'qa', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(), now, id, plan);
        return id;
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        StringBuilder cpf = new StringBuilder();
        for (int i = 0; i < 11; i++) {
            cpf.append(RANDOM.nextInt(10));
        }
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')",
                document, now, cpf.toString());
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, prefix + login, "Pessoa " + login + " Ficticia",
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void removeFirm(String firm) {
        for (String stream : jdbc.queryForList("SELECT id FROM capture_stream WHERE scope_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM capture_stream_daily_stats WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_read_failures WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_stream_alerts WHERE stream_id = ?", stream);
        }
        jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
        jdbc.update("DELETE FROM provider_rate_slots WHERE scope_key = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM terms_acceptances WHERE accounting_firm_id = ?", firm);
        for (String company : jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?",
                    company);
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?",
                    company);
            for (int pass = 0; pass < 3; pass++) {
                for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE"
                        + " table_schema = DATABASE() AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                    try {
                        jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", company);
                    } catch (DataAccessException ignored) {
                        // a child table first - the next pass
                    }
                }
            }
        }
        jdbc.update("DELETE FROM capture_priority_requests WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM recovery_tasks WHERE accounting_firm_id = ?", firm);
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
        }
        jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firm);
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> user : users) {
            for (String table : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings",
                    "password_reset_tokens", "user_access_profiles", "users_companies")) {
                jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", user.get("id"));
            }
        }
        List<String> documents = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        documents.forEach(document -> jdbc.update("DELETE FROM documents WHERE id = ?", document));
        users.forEach(user -> jdbc.update("DELETE FROM documents WHERE id = ?", user.get("document_id")));
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }
}
