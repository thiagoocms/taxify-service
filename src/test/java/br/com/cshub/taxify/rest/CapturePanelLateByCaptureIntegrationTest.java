package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.service.capture.nsu.NsuHealthService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Spec 2026-12-02 (ATR-RN-01 to 08; CA-ATR-01 to 13): the SIEG "late" of the capture panel by the capture that brings the notes.
 * Today is 02/12/2026 10:00 in Recife; the firm's NSU is in the parallel. Fictitious data only.
 *
 * <p><b>Só roda contra um MySQL local</b> ({@code DB_HOST=localhost}); cada teste confere a URL real da conexão.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.platform.admin-logins=it.atr.csadmin",
        "taxify.platform.firm-id=" + CapturePanelLateByCaptureIntegrationTest.PLATFORM_FIRM,
        "taxify.capture-panel.platform-enabled=true",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-",
        "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-", "fiscal-xml.sync.reference-date=2026-12-01"
})
class CapturePanelLateByCaptureIntegrationTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000a7a01";
    private static final String BASE = "/api/v1";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final String CSADMIN = "it.atr.csadmin";
    private static final Random RANDOM = new Random();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0);
    private static final ZoneId RECIFE = ZoneId.of("America/Recife");

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock lateByCaptureTestClock() {
            return new MutableClock(NOW);
        }
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MutableClock clock;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private CapturePanelProperties panelProperties;
    @Autowired
    private FiscalXmlSyncProperties syncProperties;
    @Autowired
    private FirmCaptureProviderRepository providerRepository;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @MockitoSpyBean
    private NsuHealthService healthService;

    private final List<String> firms = new CopyOnWriteArrayList<>();
    private final String prefix = "itatr" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    private String firmA;
    private String firmB;
    private String planA;
    private String company;
    private String streamA;

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        clock.set(NOW);
        panelProperties.setPlatformEnabled(true);
        panelProperties.setLateByCaptureEnabled(true);
        syncProperties.setEnabled(true);
        syncProperties.setCron("0 0/5 * * * *");
        syncProperties.setBatchSize(2);
        removeFirm(PLATFORM_FIRM);
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);

        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'CS Hub (teste)')",
                PLATFORM_FIRM, Timestamp.valueOf(NOW));
        user(PLATFORM_FIRM, CSADMIN, "ADMIN", null);
        firmA = firm("Escritório Exemplo");
        firmB = firm("Escritório Beta");
        planA = plan(firmA);
        company = company(firmA, "Têxtil Exemplo Ltda", planA);
        user(firmA, "carla.admin", "ADMIN", null);
        user(firmA, "ana.fiscal", "EMPLOYEE", "FISCAL");
        user(firmB, "bia.admin", "ADMIN", null);
        streamA = parallelStream(firmA);
        verified(company, NOW.minusHours(27));
    }

    @AfterEach
    void tearDown() {
        Mockito.reset(healthService);
        rootLogger.detachAppender(logs);
        panelProperties.setLateByCaptureEnabled(false);
        panelProperties.setSiegFreshHours(24);
        syncProperties.setBatchSize(2);
        syncProperties.setCron("0 0/5 * * * *");
        for (String firm : firms) {
            removeFirm(firm);
        }
        firms.clear();
        removeFirm(PLATFORM_FIRM);
    }

    // ================================================================== ATR-RN-01, 04: the NSU basis

    /** CA-ATR-01 / CT-01: a 27 h old count does not make a company with a healthy NSU late. */
    @Test
    void healthyNsuKeepsTheCompanyUpToDateAndShowsTheCountAsInformation() throws Exception {
        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company);
        assertThat(row.get("status").asText()).isEqualTo("EM_DIA");
        JsonNode freshness = row.at("/channels/SIEG/freshness");
        assertThat(freshness.get("basis").asText()).isEqualTo("NSU");
        assertThat(freshness.get("limitHours").asInt()).isEqualTo(48);
        assertThat(freshness.get("countedAgoHours").asInt()).isEqualTo(27);
        assertThat(freshness.get("info").asText()).isEqualTo("Total do SIEG conferido há 27 h; as notas entram pelo NSU");
        assertThat(row.at("/channels/SIEG/mode").asText()).isEqualTo("PARALLEL");
    }

    /** CA-ATR-12 / CT-18: with the key off the answer is the old one and the new fields are null. */
    @Test
    void withTheKeyOffTheAnswerIsTheOldOne() throws Exception {
        panelProperties.setLateByCaptureEnabled(false);
        JsonNode view = ok(get(BASE + "/capture-panel"), token("carla.admin"));
        JsonNode row = row(view, company);
        assertThat(row.get("status").asText()).isEqualTo("ATRASADA");
        assertThat(row.get("statusReason").asText()).isEqualTo("Sem verificação completa há 27 h");
        assertThat(row.at("/channels/SIEG/freshness").isNull()).isTrue();
        assertThat(view.at("/queue/slow").isNull()).isTrue();
        assertThat(view.at("/queue/slowMessage").isNull()).isTrue();
        assertThat(logs.list).noneSatisfy(event -> assertThat(event.getFormattedMessage()).startsWith("capture.panel.late "));
    }

    /** CA-ATR-06 / CT-03: the ceiling of the count is 48 h, strictly after. */
    @Test
    void theCountCeilingMakesTheCompanyLate() throws Exception {
        verified(company, NOW.minusHours(48));
        assertThat(row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company).get("status").asText()).isEqualTo("EM_DIA");
        verified(company, NOW.minusHours(49));
        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company);
        assertThat(row.get("status").asText()).isEqualTo("ATRASADA");
        assertThat(row.get("statusReason").asText()).isEqualTo("Total do SIEG não conferido há 49 h: a falta de notas não está sendo comparada");
    }

    /** CA-ATR-08: the first load not done means the period basis. */
    @Test
    void firstLoadInProgressUsesThePeriodBasis() throws Exception {
        jdbc.update("UPDATE capture_stream SET first_load_done_at = NULL WHERE id = ?", streamA);
        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company);
        assertThat(row.at("/channels/SIEG/freshness/basis").asText()).isEqualTo("PERIOD");
        assertThat(row.get("status").asText()).isEqualTo("ATRASADA");
        assertThat(row.at("/channels/SIEG/freshness/info").isNull()).isTrue();
    }

    // ================================================================== ATR-RN-02, 03: the NSU health

    /** CA-ATR-02 / CT-02 / CT-14: stopped for more than 120 min, in Recife time. */
    @Test
    void stoppedNsuMakesEveryCompanyOfTheFirmLate() throws Exception {
        upToDate(streamA, NOW.minusMinutes(120));
        assertThat(row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company).get("status").asText()).isEqualTo("EM_DIA");
        upToDate(streamA, NOW.minusMinutes(150));
        JsonNode view = ok(get(BASE + "/capture-panel"), token("carla.admin"));
        JsonNode row = row(view, company);
        assertThat(row.get("status").asText()).isEqualTo("ATRASADA");
        assertThat(row.get("statusReason").asText()).isEqualTo("Captura pelo NSU parada: em dia pela última vez em 02/12 07:30 (escritório)");
        assertThat(row.at("/channels/SIEG/status").asText()).isEqualTo("ATRASADA");
        // CA-ATR-10: the filter follows the same base
        assertThat(ids(ok(get(BASE + "/capture-panel?tipo=NFE_RECEBIDAS"), token("carla.admin")))).contains(company);
        assertThat(ids(ok(get(BASE + "/capture-panel?tipo=EVENTOS"), token("carla.admin")))).contains(company);
    }

    /** CA-ATR-03: no key, or failures in a row, is an error of the firm's capture. */
    @Test
    void keyProblemAndFailuresInARowAreErrors() throws Exception {
        jdbc.update("UPDATE capture_stream SET failure_code = 'PROVIDER_AUTH_FAILED' WHERE id = ?", streamA);
        JsonNode auth = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company);
        assertThat(auth.get("status").asText()).isEqualTo("COM_ERRO");
        assertThat(auth.get("statusReason").asText()).isEqualTo("Captura pelo NSU sem chave válida do SIEG (escritório)");
        assertThat(auth.at("/channels/SIEG/status").asText()).isEqualTo("COM_ERRO");

        jdbc.update("UPDATE capture_stream SET failure_code = NULL, consecutive_failures = 6 WHERE id = ?", streamA);
        JsonNode failing = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company);
        assertThat(failing.get("status").asText()).isEqualTo("COM_ERRO");
        assertThat(failing.get("statusReason").asText()).isEqualTo("Captura pelo NSU falhando: 6 tentativas seguidas sem sucesso (escritório)");
    }

    /** CA-ATR-04 / CA-ATR-05: ATTENTION levels and a gap do not change the situation. */
    @Test
    void attentionLevelsAndTheGapDoNotChangeTheSituation() throws Exception {
        upToDate(streamA, NOW.minusMinutes(45));
        jdbc.update("UPDATE capture_stream SET consecutive_failures = 3, gap_from = 1200, gap_to = 1210 WHERE id = ?", streamA);
        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company);
        assertThat(row.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(row.at("/channels/SIEG/nsu/health").asText()).as("a problem of the firm's flow, but not a late capture").isEqualTo("ATTENTION");
    }

    /** CA-ATR-13: another firm's NSU never reaches this firm's companies. */
    @Test
    void anotherFirmsStoppedNsuChangesNothing() throws Exception {
        String planB = plan(firmB);
        String other = company(firmB, "Indústria Fictícia SA", planB);
        verified(other, NOW.minusHours(1));
        String streamB = parallelStream(firmB);
        upToDate(streamB, NOW.minusHours(5));

        JsonNode carlaView = ok(get(BASE + "/capture-panel"), token("carla.admin"));
        assertThat(ids(carlaView)).containsExactly(company);
        assertThat(row(carlaView, company).get("status").asText()).isEqualTo("EM_DIA");
        assertThat(ids(ok(get(BASE + "/capture-panel"), token("ana.fiscal")))).isEmpty();
        assertThat(status(call(auth(get(BASE + "/capture-panel/companies/" + other), token("carla.admin"))))).isEqualTo(404);
        JsonNode platform = ok(get(BASE + "/platform/capture-panel?size=100&firmId=" + firmB), token(CSADMIN));
        assertThat(row(platform, other).get("status").asText()).isEqualTo("ATRASADA");
    }

    // ================================================================== ATR-RN-05, 06: the period basis and the slow queue

    /** CA-ATR-07 / CA-ATR-09 / CT-06: the limit follows the lap; the queue is slow; the firm sees no numbers. */
    @Test
    void periodBasisFollowsTheLapAndTheQueueIsSlow() throws Exception {
        // a firm without NSU: 3 eligible companies, one per round, one round per 30 min -> lap 90 min against a 60 min meta
        panelProperties.setSiegFreshHours(1);
        syncProperties.setBatchSize(1);
        syncProperties.setCron("0 0/30 * * * *");
        String plain = firm("Escritório Sem NSU");
        String planPlain = plan(plain);
        String first = company(plain, "Comércio Teste Ltda", planPlain);
        String second = company(plain, "Confecção Modelo ME", planPlain);
        verified(first, NOW.minusMinutes(100));  // limit = max(60, ceil(90 x 1.25) = 113) = 113 min
        verified(second, NOW.minusMinutes(114));
        jdbc.update("UPDATE fiscal_xml_sync_control SET last_attempt_at = ? WHERE company_id = ?", Timestamp.valueOf(NOW.minusMinutes(5)), first);
        user(plain, "paulo.admin", "ADMIN", null);

        JsonNode view = ok(get(BASE + "/capture-panel"), token("paulo.admin"));
        assertThat(row(view, first).get("status").asText()).isEqualTo("EM_DIA");
        assertThat(row(view, first).at("/channels/SIEG/freshness/basis").asText()).isEqualTo("PERIOD");
        assertThat(row(view, first).at("/channels/SIEG/freshness/limitHours").asInt()).isEqualTo(2);
        assertThat(row(view, second).get("status").asText()).isEqualTo("ATRASADA");
        assertThat(row(view, second).get("statusReason").asText()).isEqualTo("Sem verificação completa há 1 h");
        assertThat(view.at("/queue/slow").asBoolean()).isTrue();
        assertThat(view.at("/queue/slowMessage").asText()).isEqualTo("A fila do SIEG está levando mais de 1 h por volta");
        assertThat(view.at("/queue/theoreticalLapMinutes").isNull()).as("the firm sees no platform numbers").isTrue();

        JsonNode platform = ok(get(BASE + "/platform/capture-panel?size=100&firmId=" + plain), token(CSADMIN));
        assertThat(platform.at("/queue/slow").asBoolean()).isTrue();
        assertThat(platform.at("/queue/slowMessage").asText()).startsWith("A fila do SIEG leva cerca de ").contains("meta de 1 h");
    }

    /** CA-ATR-09 reversed: the lap inside the meta is not slow. */
    @Test
    void aLapInsideTheMetaIsNotSlow() throws Exception {
        jdbc.update("UPDATE fiscal_xml_sync_control SET last_attempt_at = ? WHERE company_id = ?", Timestamp.valueOf(NOW.minusMinutes(5)), company);
        JsonNode view = ok(get(BASE + "/capture-panel"), token("carla.admin"));
        assertThat(view.at("/queue/slow").isBoolean()).isTrue();
        assertThat(view.at("/queue/slow").asBoolean()).isFalse();
        assertThat(view.at("/queue/slowMessage").isNull()).isTrue();
    }

    // ================================================================== ATR-RN-08, logs, queries

    /** CA-ATR-11: the health unavailable - 200, the period basis, the log. */
    @Test
    void healthUnavailableFallsBackToThePeriodBasis() throws Exception {
        Mockito.doThrow(new IllegalStateException("boom")).when(healthService).evaluateFirms(anyCollection());
        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company);
        assertThat(row.at("/channels/SIEG/freshness/basis").asText()).isEqualTo("PERIOD");
        assertThat(row.get("status").asText()).isEqualTo("ATRASADA");
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .isEqualTo("capture.panel.late.nsu.unavailable error=IllegalStateException"));
    }

    /** The new read fails once: the basis is PERIOD but the NSU block still reads its health the old way (the strip stays). */
    @Test
    void theNsuBlockKeepsItsHealthWhenTheSharedReadFails() throws Exception {
        upToDate(streamA, NOW.minusMinutes(150));
        Mockito.doThrow(new IllegalStateException("boom")).doCallRealMethod().when(healthService).evaluateFirms(anyCollection());
        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), company);
        assertThat(row.at("/channels/SIEG/freshness/basis").asText()).isEqualTo("PERIOD");
        assertThat(row.at("/channels/SIEG/nsu/health").asText()).isEqualTo("CRITICAL");
        assertThat(row.at("/channels/SIEG/nsu/reasons").toString()).contains("STALE_CRITICAL");
    }

    /** The health is read once per request, the log has only counts and ids. */
    @Test
    void healthIsReadOnceAndTheLogHasOnlyIdsAndCounts() throws Exception {
        Mockito.clearInvocations(healthService);
        upToDate(streamA, NOW.minusMinutes(150));
        ok(get(BASE + "/capture-panel"), token("carla.admin"));
        Mockito.verify(healthService, Mockito.times(1)).evaluateFirms(anyCollection());
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .startsWith("capture.panel.late firm=" + firmA + " nsuBasis=1 periodBasis=0 lateNsu=1 errorNsu=0 latePeriod=0 lateCount=0"));
        for (String document : jdbc.queryForList("SELECT d.number FROM documents d JOIN companies c ON c.document_id = d.id"
                + " WHERE c.accounting_firm_id = ?", String.class, firmA)) {
            assertThat(logs.list).noneSatisfy(event -> assertThat(event.getFormattedMessage()).contains(document));
        }
    }

    // ================================================================== helpers

    private String parallelStream(String firm) {
        providerRepository.upsert(UUID.fromString(firm), "SIEG", "NSU", true, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 20), "it", NOW);
        CaptureStreamRepository.Stream stream = streamRepository.ensureFirmStream(UUID.fromString(firm), "SIEG", "NSU",
                NOW.atZone(RECIFE).toInstant());
        jdbc.update("UPDATE capture_stream SET first_load_done_at = ?, last_up_to_date_at = ?, consecutive_failures = 0,"
                        + " failure_code = NULL WHERE id = ?", utc(NOW.minusDays(3)), utc(NOW.minusMinutes(5)), stream.id());
        return stream.id();
    }

    private void upToDate(String stream, LocalDateTime recife) {
        jdbc.update("UPDATE capture_stream SET last_up_to_date_at = ? WHERE id = ?", utc(recife), stream);
    }

    private static Timestamp utc(LocalDateTime recife) {
        Instant instant = recife.atZone(RECIFE).toInstant();
        return Timestamp.valueOf(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    /** The SIEG control row and the December counts of both sides, both checked at {@code checkedAt}, nothing missing. */
    private void verified(String companyId, LocalDateTime checkedAt) {
        jdbc.update("DELETE FROM capture_period_counts WHERE company_id = ?", companyId);
        jdbc.update("DELETE FROM fiscal_xml_sync_control WHERE company_id = ?", companyId);
        jdbc.update("INSERT INTO fiscal_xml_sync_control (id, company_id, deleted, created_by, created_date, last_attempt_at,"
                        + " received_events_checked_on, issued_events_checked_on, service_invoices_checked_on)"
                        + " VALUES (?, ?, 0, 'it', ?, ?, ?, ?, ?)", UUID.randomUUID().toString(), companyId, Timestamp.valueOf(NOW),
                Timestamp.valueOf(NOW.minusMinutes(20)), java.sql.Date.valueOf(NOW.toLocalDate()), java.sql.Date.valueOf(NOW.toLocalDate()),
                java.sql.Date.valueOf(NOW.toLocalDate()));
        for (String side : List.of("RECEIVED", "ISSUED")) {
            jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                            + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by,"
                            + " created_date, deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-12', ?, ?, 5, ?, 5, ?, 'it', ?, 0)",
                    UUID.randomUUID().toString(), companyId, side, java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)),
                    java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)), Timestamp.valueOf(checkedAt), Timestamp.valueOf(checkedAt),
                    Timestamp.valueOf(NOW));
        }
    }

    private String firm(String name) {
        String id = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', ?)", id, now,
                name + " " + prefix);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), id, now);
        firms.add(id);
        return id;
    }

    private String plan(String firm) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano Teste', ?)",
                id, Timestamp.valueOf(NOW), firm);
        for (PlanServiceEnum service : List.of(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION)) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    private String company(String firm, String name, String plan) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, now, cnpj(digits(8), "0001"));
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, 1, 'PE')", id, now, firm, document, name);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                        + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                java.sql.Date.valueOf(LocalDate.of(2026, 1, 1)), java.sql.Date.valueOf(LocalDate.of(2027, 12, 31)), id, plan);
        return id;
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CPF')",
                document, now, digits(11));
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'it', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, CSADMIN.equals(login) ? login : prefix + login, "Pessoa " + login + " Fictícia",
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void removeFirm(String firm) {
        List<String> companies = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        for (String companyId : companies) {
            for (String table : List.of("fiscal_xml_sync_control", "capture_period_counts", "subscriptions", "users_companies",
                    "capture_stage_status")) {
                jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", companyId);
            }
        }
        jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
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
        List<String> companyDocuments = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        companyDocuments.forEach(document -> jdbc.update("DELETE FROM documents WHERE id = ?", document));
        users.forEach(user -> jdbc.update("DELETE FROM documents WHERE id = ?", user.get("document_id")));
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    /** A fictitious CNPJ with valid check digits: 8-digit root + establishment. */
    static String cnpj(String root, String establishment) {
        String base = root + establishment;
        int[] w1 = {5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int[] w2 = {6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int d1 = check(base, w1);
        int d2 = check(base + d1, w2);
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

    private static String digits(int length) {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < length; i++) {
            value.append(RANDOM.nextInt(10));
        }
        return value.toString();
    }

    private String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString(((CSADMIN.equals(login) ? login : prefix + login) + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        MvcResult result = mvc.perform(post(BASE + "/auth").contentType(MediaType.APPLICATION_JSON).content("{\"auth\":\"" + auth + "\"}"))
                .andReturn();
        assertThat(result.getResponse().getStatus()).as("login " + login).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    private static MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private MvcResult call(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn();
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, String token) throws Exception {
        MvcResult result = call(auth(request, token));
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    private static List<String> ids(JsonNode panel) {
        List<String> ids = new ArrayList<>();
        panel.at("/page/content").forEach(row -> ids.add(row.get("companyId").asText()));
        return ids;
    }

    private static JsonNode row(JsonNode panel, String companyId) {
        for (JsonNode row : panel.at("/page/content")) {
            if (row.get("companyId").asText().equals(companyId)) {
                return row;
            }
        }
        throw new AssertionError("company " + companyId + " not in the page");
    }
}
