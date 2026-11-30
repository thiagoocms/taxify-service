package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.repository.CapturePanelRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository;
import br.com.cshub.taxify.service.capture.CaptureCountsService;
import br.com.cshub.taxify.service.capture.CaptureDocumentCountMaintenance;
import br.com.cshub.taxify.service.capture.CapturePanelCompleteness;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The capture panel's completeness (spec 2026-11-30) end to end against a local MySQL: the notes of any origin make the
 * "present", the situation uses it with the key on and is untouched with it off, the matrix and its origins, the NSU signals,
 * the access isolation, the fallback when the new queries fail, a fixed number of queries and the NFS-e total of the SIEG.
 * Today is 2026-11-30 10:00 in Recife; November's window is 01/11 to 29/11, counted at 08:12. Fictitious data only.
 *
 * <p><b>Só roda contra um MySQL local</b> ({@code DB_HOST=localhost}); cada teste confere a URL real da conexão.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.capture-panel.platform-enabled=true",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-",
        "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-", "fiscal-xml.sync.reference-date=2026-11-27"
})
class CapturePanelCompletenessIntegrationTest {

    private static final String BASE = "/api/v1";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final Random RANDOM = new Random();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 30, 10, 0);
    private static final LocalDateTime COUNTED = LocalDateTime.of(2026, 11, 30, 8, 12);

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock completenessTestClock() {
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
    private CompanyRepository companyRepository;
    @Autowired
    private CaptureCountsService countsService;
    @Autowired
    private FirmCaptureProviderRepository providerRepository;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @Autowired
    private CaptureDocumentCountMaintenance countMaintenance;
    @MockitoSpyBean
    private CapturePanelRepository panelRepository;
    @MockitoSpyBean
    private CapturePanelCompleteness completenessService;
    @MockitoSpyBean
    private br.com.cshub.taxify.repository.CaptureDocumentCountRepository countRepository;

    private final List<String> firms = new CopyOnWriteArrayList<>();
    private final String prefix = "itcmp" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";

    private String firmA;
    private String firmB;
    private String planSieg;
    private String xc;
    private String carla;
    private String ana;

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        clock.set(NOW);
        panelProperties.setCompletenessEnabled(true);
        jdbc.update("DELETE FROM capture_count_state");
        firmA = firm("Escritório Exemplo");
        firmB = firm("Escritório Beta");
        planSieg = plan(firmA, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION);
        xc = company(firmA, "Têxtil Exemplo Ltda", planSieg);
        carla = user(firmA, "carla.admin", "ADMIN", null);
        ana = user(firmA, "ana.fiscal", "EMPLOYEE", "FISCAL");
        portfolio(ana, xc);
    }

    @AfterEach
    void tearDown() {
        Mockito.reset(panelRepository, completenessService, countRepository);
        panelProperties.setCompletenessEnabled(false);
        panelProperties.setCompletenessCountersEnabled(false);
        for (String firm : firms) {
            removeFirm(firm);
        }
        firms.clear();
    }

    // ================================================================== the situation and the present (CMP-RN-01, 03, 11)

    /** CA-CMP-11: with the key off nothing changes - "imported by SIEG" makes the situation and the new fields are null. */
    @Test
    void withTheKeyOffTheAnswerIsTheOldOne() throws Exception {
        panelProperties.setCompletenessEnabled(false);
        control(xc, 20, 0, 12, 0);
        notes(xc, "NFE", "ISSUER", 12, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));

        JsonNode view = ok(get(BASE + "/capture-panel"), token("carla.admin"));
        JsonNode row = row(view, xc);
        assertThat(row.get("status").asText()).isEqualTo("PENDENTE");
        assertThat(row.get("statusReason").asText()).isEqualTo("Faltam 20 NF-e recebidas e 12 NF-e emitidas");
        assertThat(row.get("completeness").isNull()).isTrue();
        assertThat(row.at("/channels/SIEG/issued/present").isNull()).isTrue();
        assertThat(row.at("/channels/SIEG/issued/missing").asInt()).isEqualTo(12);
        assertThat(view.at("/summary/completeness").isNull()).isTrue();
        // the parameter is accepted and ignored - even a value that is not a status (spec: ignored with the key off)
        assertThat(ids(ok(get(BASE + "/capture-panel?completude=MISSING"), token("carla.admin")))).containsExactly(xc);
        assertThat(ids(ok(get(BASE + "/capture-panel?completude=WHATEVER"), token("carla.admin")))).containsExactly(xc);
    }

    /** CA-CMP-01, 02, 03, 04, 16, 17, 18, 20; CT-04, 12, 19: any origin, the window, the sides, the types and the old numbers. */
    @Test
    void theNotesInTaxifyOfAnyOriginMakeTheSituation() throws Exception {
        // SIEG: received 20, issued 12 up to 29/11; the period mode delivered nothing (imported 0); a stale 1 stored
        control(xc, 20, 0, 12, 0);
        jdbc.update("UPDATE capture_period_counts SET stored_any_source_total = 2830 WHERE company_id = ?", xc);
        notes(xc, "NFE", "ISSUER", 12, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));
        notes(xc, "NFE", "RECIPIENT", 16, "SIEG", "NSU", LocalDateTime.of(2026, 11, 16, 10, 0));
        notes(xc, "NFE", "RECIPIENT", 1, "SEFAZ_DFE", "CURSOR", LocalDateTime.of(2026, 11, 17, 10, 0)); // another origin
        // CT-04: the window ends 29/11 20:59:59 (SIEG's UTC day in Recife); the next minute and the 30th are out
        notes(xc, "NFE", "RECIPIENT", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 29, 20, 59));
        notes(xc, "NFE", "RECIPIENT", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 29, 21, 0));
        notes(xc, "NFE", "RECIPIENT", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 30, 9, 0));
        // never another type or role, nor a deleted note
        notes(xc, "NFCE", "ISSUER", 5, "SIEG", "NSU", LocalDateTime.of(2026, 11, 10, 10, 0));
        notes(xc, "NFE", "THIRD_PARTY", 7, "SEFAZ_DFE", "CURSOR", LocalDateTime.of(2026, 11, 10, 10, 0));
        notes(xc, "NFE", "RECIPIENT", 3, "SIEG", "NSU", LocalDateTime.of(2026, 11, 12, 10, 0));
        jdbc.update("UPDATE fiscal_documents SET deleted = 1 WHERE company_id = ? AND issue_date = ?", xc,
                Timestamp.valueOf(LocalDateTime.of(2026, 11, 12, 10, 0)));
        String carlaToken = token("carla.admin");

        JsonNode row = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        // 16 + 1 (SEFAZ) + 1 (29/11 20:59) = 18 of 20: the NF-e of the other side, the NFC-e and the deleted do not count
        assertThat(row.at("/channels/SIEG/received/present").asInt()).isEqualTo(18);
        assertThat(row.at("/channels/SIEG/received/missing").asInt()).isEqualTo(2);
        assertThat(row.at("/channels/SIEG/received/imported").asInt()).as("the period mode delivered nothing").isZero();
        assertThat(row.at("/channels/SIEG/received/storedAnySource").asInt()).as("obsolete: the same number").isEqualTo(18);
        assertThat(row.at("/channels/SIEG/issued/present").asInt()).isEqualTo(12);
        assertThat(row.at("/channels/SIEG/issued/missing").asInt()).isZero();
        assertThat(row.get("status").asText()).isEqualTo("PENDENTE");
        assertThat(row.get("statusReason").asText()).isEqualTo("Faltam 2 NF-e recebidas");
        assertThat(row.at("/completeness/status").asText()).isEqualTo("MISSING");
        assertThat(row.at("/completeness/text").asText()).isEqualTo("Faltam 2 NF-e recebidas, segundo o SIEG");
        assertThat(row.at("/completeness/missingTotal").asInt()).isEqualTo(2);
        assertThat(row.at("/completeness/rows").isNull()).as("the matrix is the detail's").isTrue();

        // CA-CMP-03: the NSU brings the two notes; reopening the panel (no new turn of the queue) finds it complete
        notes(xc, "NFE", "RECIPIENT", 2, "SIEG", "NSU", LocalDateTime.of(2026, 11, 20, 10, 0));
        JsonNode complete = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(complete.at("/channels/SIEG/received/missing").asInt()).isZero();
        assertThat(complete.at("/completeness/status").asText()).isEqualTo("COMPLETE");
        assertThat(complete.get("status").asText()).isEqualTo("EM_DIA");
    }

    /** CT-03: more in Taxify than SIEG informs is never a missing note. */
    @Test
    void moreInTaxifyThanTheTotalIsNotAMissingNote() throws Exception {
        control(xc, 5, 0, 0, 0);
        notes(xc, "NFE", "RECIPIENT", 8, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));

        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), xc);
        assertThat(row.at("/channels/SIEG/received/missing").asInt()).isZero();
        assertThat(row.get("status").asText()).isEqualTo("EM_DIA");
    }

    /** CA-CMP-14 / CT-05: the closed month, with no window, is the whole month and keeps being counted. */
    @Test
    void theClosedMonthIsCountedWholeAndStillShowsItsMissingNotes() throws Exception {
        clock.set(LocalDateTime.of(2026, 12, 1, 3, 0));
        control(xc, 0, 0, 0, 0);
        closedMonth(xc, "ISSUED", 10, LocalDateTime.of(2026, 12, 1, 2, 0));
        closedMonth(xc, "RECEIVED", 0, LocalDateTime.of(2026, 12, 1, 2, 0));
        notes(xc, "NFE", "ISSUER", 7, "SIEG", "NSU", LocalDateTime.of(2026, 11, 30, 20, 0));

        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), xc);
        assertThat(row.at("/channels/SIEG/issued/previousMonth/present").asInt()).isEqualTo(7);
        assertThat(row.at("/channels/SIEG/issued/previousMonth/missing").asInt()).isEqualTo(3);
        assertThat(row.at("/completeness/text").asText()).isEqualTo("Faltam 3 NF-e emitidas em nov/2026, segundo o SIEG");
    }

    // ================================================================== the detail (CMP-RN-05, 09, 13, 14)

    /** CA-CMP-05, 08, 09, 20; CT-02: the matrix, the origins, the notice and the other participations. */
    @Test
    void theDetailBringsTheMatrixWithOriginsAndNotice() throws Exception {
        control(xc, 10, 0, 0, 0);
        // received: 10 notes, 9 delivered by the SIEG (8 NSU, one of them also SEFAZ) and one only by upload
        notes(xc, "NFE", "RECIPIENT", 8, "SIEG", "NSU", LocalDateTime.of(2026, 11, 10, 10, 0));
        String bothOrigins = note(xc, "NFE", "RECIPIENT", LocalDateTime.of(2026, 11, 11, 10, 0), "SIEG", "NSU");
        source(bothOrigins, xc, "SEFAZ_DFE", "CURSOR");
        note(xc, "NFE", "RECIPIENT", LocalDateTime.of(2026, 11, 12, 10, 0), "UPLOAD", "NONE");
        notes(xc, "NFE", "THIRD_PARTY", 60, "SEFAZ_DFE", "CURSOR", LocalDateTime.of(2026, 11, 13, 10, 0));
        // CT-e: SIEG 3 (issuer) + 5 (recipient) counted with the NF-e, 9 in Taxify in any role; NFC-e issued 5 of 5
        otherCount(xc, "CTE", "ISSUED", 3, COUNTED);
        otherCount(xc, "CTE", "RECEIVED", 5, COUNTED);
        notes(xc, "CTE", "RECIPIENT", 6, "SIEG", "NSU", LocalDateTime.of(2026, 11, 14, 10, 0));
        notes(xc, "CTE", "TAKER", 3, "SEFAZ_DFE", "CURSOR", LocalDateTime.of(2026, 11, 14, 11, 0));
        otherCount(xc, "NFCE", "ISSUED", 5, COUNTED);
        notes(xc, "NFCE", "ISSUER", 5, "SIEG", "NSU", LocalDateTime.of(2026, 11, 14, 12, 0));

        JsonNode detail = ok(get(BASE + "/capture-panel/companies/" + xc), token("carla.admin"));
        JsonNode completeness = detail.get("completeness");
        assertThat(completeness.get("status").asText()).isEqualTo("COMPLETE");
        JsonNode received = matrix(completeness, "NFE", "RECEIVED", "2026-11");
        assertThat(received.get("present").asInt()).isEqualTo(10);
        assertThat(received.at("/reference/total").asInt()).isEqualTo(10);
        assertThat(received.at("/reference/source").asText()).isEqualTo("SIEG");
        assertThat(received.get("status").asText()).isEqualTo("COMPLETE");
        assertThat(received.get("siegDelivered").asInt()).isEqualTo(9);
        assertThat(received.get("notice").asText()).contains("O SIEG informa 10 e entregou 9; 1 vieram de outra origem");
        assertThat(origins(received)).containsEntry("SIEG_NSU", 9).containsEntry("SEFAZ", 1).containsEntry("UPLOAD", 1)
                .doesNotContainKey("SIEG_PERIOD");
        assertThat(received.get("windowFrom").asText()).isEqualTo("2026-11-01");
        assertThat(received.get("windowTo").asText()).isEqualTo("2026-11-29");
        assertThat(received.at("/reference/countedAt").asText()).isEqualTo("2026-11-30T08:12:00-03:00");
        JsonNode other = matrix(completeness, "NFE", "OTHER_ROLES", "2026-11");
        assertThat(other.get("present").asInt()).isEqualTo(60);
        assertThat(other.get("status").isNull()).isTrue();
        JsonNode cte = matrix(completeness, "CTE", "BOTH", "2026-11");
        assertThat(cte.get("present").asInt()).isEqualTo(9);
        assertThat(cte.at("/reference/total").asInt()).isEqualTo(8);
        assertThat(cte.get("status").asText()).isEqualTo("COMPLETE");
        assertThat(cte.get("memory").asText()).contains("3 como emitente + 5 como destinatário").contains("só o total é comparado");
        assertThat(matrix(completeness, "NFCE", "ISSUED", "2026-11").get("status").asText()).isEqualTo("COMPLETE");
        assertThat(matrix(completeness, "NFSE", "BOTH", "2026-11").get("status").asText()).isEqualTo("NO_REFERENCE");
        assertThat(matrix(completeness, "NFSE", "BOTH", "2026-11").get("reason").asText())
                .isEqualTo("o SIEG ainda não contou os dois lados");
        assertThat(detail.at("/channels/SIEG/received/siegDelivered").asInt()).isEqualTo(9);
    }

    /** CA-CMP-15 / CMP-RN-14: a company that does not use the SIEG shows the civil month and no reference. */
    @Test
    void aCompanyWithoutSiegShowsTheCivilMonth() throws Exception {
        String lone = company(firmA, "Comércio Sem SIEG Ltda", null);
        notes(lone, "NFE", "RECIPIENT", 40, "UPLOAD", "NONE", LocalDateTime.of(2026, 11, 10, 10, 0));
        String carlaToken = token("carla.admin");

        JsonNode list = row(ok(get(BASE + "/capture-panel"), carlaToken), lone);
        assertThat(list.at("/completeness/status").asText()).isEqualTo("NO_REFERENCE");
        assertThat(list.at("/completeness/text").asText()).isEqualTo("Sem total de referência");
        JsonNode detail = ok(get(BASE + "/capture-panel/companies/" + lone), carlaToken);
        JsonNode received = matrix(detail.get("completeness"), "NFE", "RECEIVED", "2026-11");
        assertThat(received.get("present").asInt()).isEqualTo(40);
        assertThat(received.get("reference").isNull()).isTrue();
        assertThat(received.get("reason").asText()).isEqualTo("a empresa não usa o SIEG");
    }

    // ================================================================== signals, filter, summary (CMP-RN-08, 10)

    /** CA-CMP-07 / CT-10: a gap or reading failures of the firm's NSU on a company with no missing note. */
    @Test
    void theNsuGapAndTheReadFailuresMakeItNotGuaranteed() throws Exception {
        control(xc, 2, 0, 0, 0);
        notes(xc, "NFE", "RECIPIENT", 2, "SIEG", "NSU", LocalDateTime.of(2026, 11, 10, 10, 0));
        providerRepository.upsert(UUID.fromString(firmA), "SIEG", "NSU", true, LocalDate.of(2026, 11, 1), null, "it", NOW);
        CaptureStreamRepository.Stream stream = streamRepository.ensureFirmStream(UUID.fromString(firmA), "SIEG", "NSU",
                NOW.atZone(java.time.ZoneId.of("America/Recife")).toInstant());
        jdbc.update("UPDATE capture_stream SET gap_from = 1200, gap_to = 1210 WHERE id = ?", stream.id());
        String carlaToken = token("carla.admin");

        JsonNode row = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(row.at("/completeness/status").asText()).isEqualTo("NOT_GUARANTEED");
        assertThat(row.at("/completeness/signals/0/channel").asText()).isEqualTo("SIEG_NSU");
        assertThat(row.at("/completeness/signals/0/signal").asText()).isEqualTo("GAP");
        assertThat(row.at("/completeness/signals/0/text").asText())
                .isEqualTo("Lacuna de NSU 1200–1210 sem recuperação: pode faltar nota desta empresa");

        jdbc.update("UPDATE capture_stream SET gap_from = NULL, gap_to = NULL WHERE id = ?", stream.id());
        jdbc.update("INSERT INTO capture_read_failures (id, stream_id, lot_from, lot_to, reason, status, attempts, reader_version,"
                        + " detected_at, created_by, created_date) VALUES (?, ?, 1, 2, 'UNREADABLE', 'PENDING', 0, 1, ?, 'it', ?)",
                UUID.randomUUID().toString(), stream.id(), Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
        JsonNode failures = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(failures.at("/completeness/status").asText()).isEqualTo("NOT_GUARANTEED");
        assertThat(failures.at("/completeness/signals/0/signal").asText()).isEqualTo("READ_FAILURES");
        assertThat(failures.at("/completeness/signals/0/text").asText()).isEqualTo("1 documentos do NSU não puderam ser lidos");
        jdbc.update("DELETE FROM capture_read_failures WHERE stream_id = ?", stream.id());
        jdbc.update("DELETE FROM capture_stream WHERE id = ?", stream.id());
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firmA);
    }

    /** CT-11: the SEFAZ queue behind is a signal that does not downgrade; the max NSU comes from the control row. */
    @Test
    void aSefazQueueBehindIsOnlyASignal() throws Exception {
        control(xc, 2, 0, 0, 0);
        notes(xc, "NFE", "RECIPIENT", 2, "SIEG", "NSU", LocalDateTime.of(2026, 11, 10, 10, 0));
        jdbc.update("INSERT INTO company_certificates (id, company_id, file_path, password_encrypted, valid_until, deleted, created_by,"
                        + " created_date) VALUES (?, ?, 'certificados/ficticio.pfx', 'senha-cifrada-ficticia', ?, 0, 'it', ?)",
                UUID.randomUUID().toString(), xc, Timestamp.valueOf(NOW.plusYears(1)), Timestamp.valueOf(NOW));
        planWith(firmA, planSieg, PlanServiceEnum.SEFAZ_INTEGRATION);
        jdbc.update("INSERT INTO sefaz_dist_control (id, company_id, ult_nsu, max_nsu, last_run_at, last_status, deleted, created_by,"
                        + " created_date) VALUES (?, ?, '000000000000010', '000000000000020', ?, 'OK', 0, 'it', ?)",
                UUID.randomUUID().toString(), xc, Timestamp.valueOf(NOW.minusMinutes(5)), Timestamp.valueOf(NOW));
        String carlaToken = token("carla.admin");

        JsonNode row = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(row.at("/completeness/status").asText()).isEqualTo("COMPLETE");
        assertThat(row.at("/completeness/signals/0/channel").asText()).isEqualTo("SEFAZ");
        assertThat(row.at("/completeness/signals/0/signal").asText()).isEqualTo("BEHIND");
        jdbc.update("UPDATE sefaz_dist_control SET ult_nsu = '000000000000020' WHERE company_id = ?", xc);
        JsonNode detail = ok(get(BASE + "/capture-panel/companies/" + xc), carlaToken);
        assertThat(detail.at("/completeness/signals/0/signal").asText()).isEqualTo("UP_TO_DATE");
        JsonNode list = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(list.at("/completeness/signals").size()).as("the list only brings what needs attention").isZero();
    }

    /** CT-17: the filter is applied after the evaluation; the summary counts the whole base. */
    @Test
    void theFilterAndTheSummaryOfTheCompleteness() throws Exception {
        control(xc, 5, 0, 0, 0); // missing 5
        String ok1 = company(firmA, "Confecção Modelo ME", planSieg);
        control(ok1, 3, 0, 0, 0);
        notes(ok1, "NFE", "RECIPIENT", 3, "SIEG", "NSU", LocalDateTime.of(2026, 11, 10, 10, 0));
        String none = company(firmA, "Indústria Fictícia SA", null);
        String carlaToken = token("carla.admin");

        JsonNode missing = ok(get(BASE + "/capture-panel?completude=MISSING"), carlaToken);
        assertThat(ids(missing)).containsExactly(xc);
        assertThat(missing.at("/page/totalElements").asInt()).isEqualTo(1);
        assertThat(missing.at("/summary/completeness/MISSING").asInt()).isEqualTo(1);
        assertThat(missing.at("/summary/completeness/COMPLETE").asInt()).isEqualTo(1);
        assertThat(missing.at("/summary/completeness/NO_REFERENCE").asInt()).isEqualTo(1);
        assertThat(missing.at("/summary/completeness/NOT_GUARANTEED").asInt()).isZero();
        assertThat(ids(ok(get(BASE + "/capture-panel?completude=COMPLETE,NO_REFERENCE"), carlaToken)))
                .containsExactlyInAnyOrder(ok1, none);
        assertThat(status(call(auth(get(BASE + "/capture-panel?completude=WHATEVER"), carlaToken)))).isEqualTo(400);
    }

    // ================================================================== isolation, fallback, cost

    /** CA-CMP-12 / CT-14: another firm's company and a company outside the FISCAL's portfolio are a 404, with no completeness. */
    @Test
    void isolationByFirmAndPortfolio() throws Exception {
        control(xc, 1, 0, 0, 0);
        String otherInFirm = company(firmA, "Comércio Teste Ltda", planSieg);
        String foreign = company(firmB, "Indústria Fictícia SA", plan(firmB, PlanServiceEnum.SIEG_INTEGRATION));
        control(otherInFirm, 1, 0, 0, 0);
        control(foreign, 1, 0, 0, 0);
        String anaToken = token("ana.fiscal");

        assertThat(ids(ok(get(BASE + "/capture-panel"), anaToken))).containsExactly(xc);
        assertThat(ok(get(BASE + "/capture-panel/companies/" + xc), anaToken).at("/completeness/status").asText()).isEqualTo("MISSING");
        MvcResult outsidePortfolio = call(auth(get(BASE + "/capture-panel/companies/" + otherInFirm), anaToken));
        assertThat(status(outsidePortfolio)).isEqualTo(404);
        assertThat(outsidePortfolio.getResponse().getContentAsString()).doesNotContain("completeness");
        assertThat(status(call(auth(get(BASE + "/capture-panel/companies/" + foreign), token("carla.admin"))))).isEqualTo(404);
        // the summary counts only the portfolio
        assertThat(ok(get(BASE + "/capture-panel"), anaToken).at("/summary/completeness/MISSING").asInt()).isEqualTo(1);
    }

    /** CT-16: a failure of the new queries leaves the panel up with the old rule, and the log carries only the class. */
    @Test
    void whenTheNewQueriesFailThePanelKeepsTheOldRule() throws Exception {
        control(xc, 20, 0, 12, 0);
        notes(xc, "NFE", "ISSUER", 12, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));
        Mockito.doThrow(new IllegalStateException("boom 12345678000190 token=abc123")).when(panelRepository)
                .presents(any());

        JsonNode view = ok(get(BASE + "/capture-panel"), token("carla.admin"));
        JsonNode row = row(view, xc);
        assertThat(row.get("completeness").isNull()).isTrue();
        assertThat(row.at("/channels/SIEG/issued/present").isNull()).isTrue();
        assertThat(row.get("statusReason").asText()).as("the old rule: imported by SIEG").isEqualTo("Faltam 20 NF-e recebidas e 12 NF-e emitidas");
        assertThat(view.at("/summary/completeness").isNull()).isTrue();
    }

    /** CT-16 (review): an unexpected failure evaluating or writing one company's completeness is that company's null, never a 500. */
    @Test
    void anUnexpectedFailureOfOneCompanyNeverBecomesA500() throws Exception {
        control(xc, 20, 0, 12, 0);
        notes(xc, "NFE", "ISSUER", 12, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));
        String carlaToken = token("carla.admin");
        Mockito.doThrow(new IllegalStateException("boom")).when(completenessService).evaluate(any(), any(), any(), any());
        JsonNode evaluating = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(evaluating.get("completeness").isNull()).isTrue();
        assertThat(evaluating.get("statusReason").asText()).as("the old rule").isEqualTo("Faltam 20 NF-e recebidas e 12 NF-e emitidas");

        Mockito.reset(completenessService);
        Mockito.doThrow(new IllegalStateException("boom")).when(completenessService).dto(any(), org.mockito.ArgumentMatchers.anyBoolean());
        assertThat(row(ok(get(BASE + "/capture-panel"), carlaToken), xc).get("completeness").isNull()).isTrue();
        assertThat(ok(get(BASE + "/capture-panel/companies/" + xc), carlaToken).get("completeness").isNull()).isTrue();
    }

    /** Review: a SIEG note delivered in a mode that is neither period nor NSU is an "other" origin, never lost. */
    @Test
    void aSiegNoteOfAnotherModeCountsAsOtherOrigin() throws Exception {
        control(xc, 1, 0, 0, 0);
        note(xc, "NFE", "RECIPIENT", LocalDateTime.of(2026, 11, 10, 10, 0), "SIEG", "CURSOR");
        JsonNode received = matrix(ok(get(BASE + "/capture-panel/companies/" + xc), token("carla.admin")).get("completeness"), "NFE", "RECEIVED", "2026-11");
        assertThat(origins(received)).containsEntry("OTHER", 1).doesNotContainKey("SIEG_NSU");
    }

    // ================================================================== the day counters (CMP-RN-12)

    /**
     * The panel reads only the counters the maintenance built (decision of 2026-11-30: up to about 5 minutes old, always fast) and says
     * when they were counted; the detail counts its one company now. A table never built, old (three intervals) or off, and a company in the
     * stale list, are counted live.
     */
    @Test
    void thePanelReadsTheCountersAndSaysWhenTheyWereCounted() throws Exception {
        control(xc, 20, 0, 12, 0);
        notes(xc, "NFE", "RECIPIENT", 17, "SIEG", "NSU", LocalDateTime.of(2026, 11, 16, 10, 0));
        notes(xc, "NFE", "ISSUER", 12, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));
        notes(xc, "NFE", "RECIPIENT", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 29, 21, 0)); // outside the window
        panelProperties.setCompletenessCountersEnabled(true);
        String carlaToken = token("carla.admin");

        // never built: live, counted now
        JsonNode live = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(live.at("/channels/SIEG/received/present").asInt()).isEqualTo(17);
        assertThat(live.at("/completeness/countedAt").isNull()).isTrue();

        assertThat(countMaintenance.runOnce()).as("the first run is the backfill of every company").isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total), 0) FROM fiscal_document_day_counts WHERE company_id = ?", Integer.class, xc))
                .isEqualTo(17 + 12 + 1);
        JsonNode built = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(built.at("/channels/SIEG/received/present").asInt()).isEqualTo(17);
        assertThat(built.at("/channels/SIEG/issued/present").asInt()).isEqualTo(12);
        assertThat(built.at("/completeness/countedAt").asText()).as("when it was counted, with the offset of Recife").endsWith("-03:00");

        // the list comes from the table: a tampered number shows; the detail counts its one company now
        jdbc.update("UPDATE fiscal_document_day_counts SET total = total + 100 WHERE company_id = ? AND company_role = 'RECIPIENT'", xc);
        assertThat(row(ok(get(BASE + "/capture-panel"), carlaToken), xc).at("/channels/SIEG/received/present").asInt()).isEqualTo(117);
        JsonNode detail = ok(get(BASE + "/capture-panel/companies/" + xc), carlaToken);
        assertThat(detail.at("/channels/SIEG/received/present").asInt()).isEqualTo(17);
        assertThat(detail.at("/completeness/countedAt").isNull()).isTrue();

        // a note saved after the build is in the next recount, not before (up to the interval late)
        notes(xc, "NFE", "RECIPIENT", 1, "SIEG", "NSU", LocalDateTime.of(2026, 11, 17, 10, 0));
        assertThat(row(ok(get(BASE + "/capture-panel"), carlaToken), xc).at("/channels/SIEG/received/present").asInt()).isEqualTo(117);
        countMaintenance.runOnce();
        assertThat(row(ok(get(BASE + "/capture-panel"), carlaToken), xc).at("/channels/SIEG/received/present").asInt()).isEqualTo(18);

        // a table built long ago (more than three intervals) is not read
        jdbc.update("UPDATE fiscal_document_day_counts SET total = total + 100 WHERE company_id = ?", xc);
        jdbc.update("UPDATE capture_count_state SET built_at = ?", Timestamp.valueOf(LocalDateTime.now().minusHours(2)));
        JsonNode old = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(old.at("/channels/SIEG/received/present").asInt()).isEqualTo(18);
        assertThat(old.at("/completeness/countedAt").isNull()).isTrue();
        // and with the key off the counters are not read either
        jdbc.update("UPDATE capture_count_state SET built_at = ?", Timestamp.valueOf(LocalDateTime.now()));
        panelProperties.setCompletenessCountersEnabled(false);
        assertThat(row(ok(get(BASE + "/capture-panel"), carlaToken), xc).at("/channels/SIEG/received/present").asInt()).isEqualTo(18);
    }

    /**
     * A company whose counters keep failing does not hold the state back (it would turn every run into a full one): it is kept in
     * the stale list, the panel counts it live, and it is tried again - and cleared - on the next run.
     */
    @Test
    void aCompanyThatFailsToRebuildIsKeptStaleAndCountedLive() throws Exception {
        control(xc, 5, 0, 5, 0);
        notes(xc, "NFE", "ISSUER", 5, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));
        panelProperties.setCompletenessCountersEnabled(true);
        Mockito.doThrow(new IllegalStateException("boom")).when(countRepository).rebuild(org.mockito.ArgumentMatchers.eq(UUID.fromString(xc)), any());
        countMaintenance.runOnce();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM capture_count_state", Integer.class)).as("the state advanced").isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT company_id FROM capture_count_stale", String.class)).contains(xc);
        String carlaToken = token("carla.admin");
        jdbc.update("UPDATE fiscal_document_day_counts SET total = total + 100 WHERE company_id = ?", xc);
        JsonNode stale = row(ok(get(BASE + "/capture-panel"), carlaToken), xc);
        assertThat(stale.at("/channels/SIEG/issued/present").asInt()).as("live, the tampered table is not read").isEqualTo(5);
        assertThat(stale.at("/completeness/countedAt").isNull()).isTrue();

        Mockito.reset(countRepository);
        countMaintenance.runOnce();
        assertThat(jdbc.queryForList("SELECT company_id FROM capture_count_stale", String.class)).doesNotContain(xc);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total), 0) FROM fiscal_document_day_counts WHERE company_id = ?", Integer.class, xc)).isEqualTo(5);
    }

    /**
     * The rebuild reads at READ COMMITTED, without locking: it neither waits for a transaction that is saving notes of the company
     * nor makes it wait (at REPEATABLE READ the {@code INSERT ... SELECT} locks what it reads and waits up to 50 s).
     */
    @Test
    void theRebuildNeverWaitsForATransactionSavingNotes() throws Exception {
        control(xc, 1, 0, 1, 0);
        notes(xc, "NFE", "ISSUER", 3, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));
        try (java.sql.Connection writer = jdbc.getDataSource().getConnection()) {
            writer.setAutoCommit(false);
            try (java.sql.PreparedStatement insert = writer.prepareStatement(DOCUMENT_SQL)) {
                Object[] args = documentArgs(UUID.randomUUID().toString(), xc, "NFE", "ISSUER", LocalDateTime.of(2026, 11, 16, 10, 0), "SIEG");
                for (int i = 0; i < args.length; i++) {
                    insert.setObject(i + 1, args[i]);
                }
                insert.executeUpdate();
                // the writer is still open (uncommitted): the rebuild answers at once, with what is committed
                CompletableFuture<Integer> rebuild = CompletableFuture.supplyAsync(() -> countRepository.rebuild(UUID.fromString(xc), LocalDate.of(2026, 10, 1)));
                assertThat(rebuild.get(10, java.util.concurrent.TimeUnit.SECONDS)).isPositive();
                // and the writer was not made to wait: it commits at once
                writer.commit();
            }
        }
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total), 0) FROM fiscal_document_day_counts WHERE company_id = ?", Integer.class, xc)).isEqualTo(3);
    }

    /** Two instances running the maintenance together: one at a time (named lock), no error, the table right. */
    @Test
    void twoRunsAtTheSameTimeLeaveTheRightCounts() throws Exception {
        control(xc, 5, 0, 5, 0);
        notes(xc, "NFE", "ISSUER", 5, "SIEG", "NSU", LocalDateTime.of(2026, 11, 15, 10, 0));
        CountDownLatch go = new CountDownLatch(1);
        List<CompletableFuture<Integer>> runs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            runs.add(CompletableFuture.supplyAsync(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return countMaintenance.runOnce();
            }));
        }
        go.countDown();
        List<Integer> results = runs.stream().map(CompletableFuture::join).toList();
        assertThat(results).as("at least one run did the work").anyMatch(done -> done >= 1);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total), 0) FROM fiscal_document_day_counts WHERE company_id = ?", Integer.class, xc))
                .isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM capture_count_state", Integer.class)).isEqualTo(1);
    }

    /** CA-CMP-10 / CT-18: the same number of SELECTs with 3 and with 30 companies, and the count reads the covering index. */
    @Test
    void aFixedNumberOfQueriesAndTheCoveringIndex() throws Exception {
        control(xc, 5, 0, 5, 0);
        notes(xc, "NFE", "ISSUER", 5, "SIEG", "NSU", LocalDateTime.of(2026, 11, 10, 10, 0));
        for (int i = 0; i < 2; i++) {
            String more = company(firmA, "Empresa Fictícia " + i, planSieg);
            control(more, 2, 0, 2, 0);
            notes(more, "NFE", "ISSUER", 2, "SIEG", "NSU", LocalDateTime.of(2026, 11, 10, 10, 0));
        }
        String carlaToken = token("carla.admin");
        ok(get(BASE + "/capture-panel"), carlaToken); // warms the caches
        long few = selects(() -> ok(get(BASE + "/capture-panel?size=100"), carlaToken));
        for (int i = 0; i < 27; i++) {
            String more = company(firmA, "Empresa Fictícia B" + i, planSieg);
            control(more, 2, 0, 2, 0);
            notes(more, "NFE", "ISSUER", 2, "SIEG", "NSU", LocalDateTime.of(2026, 11, 10, 10, 0));
        }
        long many = selects(() -> ok(get(BASE + "/capture-panel?size=100"), carlaToken));
        assertThat(many).as("SELECTs with 30 companies and with 3").isEqualTo(few);

        // the notes' count by role in a window is answered by idx_fd_company_type_issue_role alone (a table this small makes the
        // optimizer pick any index, so the index is named: the point is that it covers the query)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()"
                + " AND table_name = 'fiscal_documents' AND index_name = 'idx_fd_company_type_issue_role'", Integer.class)).isEqualTo(5);
        List<Map<String, Object>> plan = jdbc.queryForList("EXPLAIN SELECT d.company_role, COUNT(*) FROM fiscal_documents d"
                        + " USE INDEX (idx_fd_company_type_issue_role)"
                        + " WHERE d.company_id = ? AND d.document_type IN ('NFE', 'NFCE', 'CTE', 'NFSE') AND d.deleted = 0"
                        + " AND d.issue_date >= ? AND d.issue_date < ? GROUP BY d.company_role", xc,
                Timestamp.valueOf(LocalDateTime.of(2026, 10, 31, 21, 0)), Timestamp.valueOf(LocalDateTime.of(2026, 11, 29, 21, 0)));
        assertThat(String.valueOf(plan.getFirst().get("key"))).isEqualTo("idx_fd_company_type_issue_role");
        assertThat(String.valueOf(plan.getFirst().get("Extra"))).contains("Using index");
    }

    // ================================================================== the NFS-e total (CMP-RN-15)

    /** CA-CMP-13 / CT-15: the NFS-e of the same answer is kept per side; two writers of the same month leave one row. */
    @Test
    void theNfseTotalIsKeptPerSideAndTwoWritersLeaveOneRow() throws Exception {
        control(xc, 0, 0, 0, 0);
        Company company = companyRepository.findById(UUID.fromString(xc)).orElseThrow();
        YearMonth month = YearMonth.of(2026, 11);
        countsService.recordOtherTypeCounts(company, CaptureSide.ISSUED, month, null, null, 4);
        countsService.recordOtherTypeCounts(company, CaptureSide.RECEIVED, month, null, null, 2);
        assertThat(nfse(xc, "ISSUED")).isEqualTo(4);
        assertThat(nfse(xc, "RECEIVED")).isEqualTo(2);

        CountDownLatch go = new CountDownLatch(1);
        List<CompletableFuture<Void>> writers = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            int total = 10 + i;
            writers.add(CompletableFuture.runAsync(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                countsService.recordOtherTypeCounts(company, CaptureSide.ISSUED, month, null, null, total);
            }));
        }
        go.countDown();
        writers.forEach(CompletableFuture::join);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM capture_period_counts WHERE company_id = ? AND document_type = 'NFSE'"
                + " AND side = 'ISSUED' AND period_month = '2026-11'", Integer.class, xc)).isEqualTo(1);
        assertThat(nfse(xc, "ISSUED")).isIn(10, 11);
        // an absent field writes nothing, and the NFS-e rows never become a NF-e "imported" or a queue entry
        countsService.recordOtherTypeCounts(company, CaptureSide.ISSUED, YearMonth.of(2026, 10), null, null, null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM capture_period_counts WHERE company_id = ? AND period_month = '2026-10'",
                Integer.class, xc)).isZero();
        JsonNode row = row(ok(get(BASE + "/capture-panel"), token("carla.admin")), xc);
        assertThat(row.at("/channels/SIEG/received/totalSieg").asInt()).as("the NFS-e row is not the NF-e total").isZero();
    }

    // ================================================================== helpers

    private int nfse(String company, String side) {
        return jdbc.queryForObject("SELECT provider_total FROM capture_period_counts WHERE company_id = ? AND document_type = 'NFSE'"
                + " AND side = ? AND period_month = '2026-11'", Integer.class, company, side);
    }

    private static JsonNode matrix(JsonNode completeness, String type, String side, String month) {
        for (JsonNode row : completeness.get("rows")) {
            if (row.get("type").asText().equals(type) && row.get("side").asText().equals(side)
                    && row.get("month").asText().equals(month)) {
                return row;
            }
        }
        throw new AssertionError("no row " + type + " " + side + " " + month + " in " + completeness.get("rows"));
    }

    private static Map<String, Integer> origins(JsonNode row) {
        Map<String, Integer> by = new java.util.LinkedHashMap<>();
        row.get("bySource").forEach(origin -> by.put(origin.get("source").asText(), origin.get("count").asInt()));
        return by;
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

    private String plan(String firm, PlanServiceEnum... services) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano Teste', ?)",
                id, Timestamp.valueOf(NOW), firm);
        for (PlanServiceEnum service : services) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    private void planWith(String firm, String plan, PlanServiceEnum service) {
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", plan, service.name());
    }

    private String company(String firm, String name, String plan) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, now, cnpj(digits(8), "0001"));
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, 1, 'PE')", id, now, firm, document, name);
        if (plan != null) {
            jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                            + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), now,
                    java.sql.Date.valueOf(LocalDate.of(2026, 1, 1)), java.sql.Date.valueOf(LocalDate.of(2027, 12, 31)), id, plan);
        }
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
                id, now, profile, firm, document, prefix + login, "Pessoa " + login + " Fictícia",
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void portfolio(String user, String company) {
        jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'MEMBER', 0, ?, 'it')", user, company, Timestamp.valueOf(NOW));
    }

    /** The SIEG control row and November's counts of both sides: window 01/11 to 29/11, counted today at 08:12. */
    private void control(String company, int receivedTotal, int receivedImported, int issuedTotal, int issuedImported) {
        jdbc.update("DELETE FROM capture_period_counts WHERE company_id = ?", company);
        jdbc.update("DELETE FROM fiscal_xml_sync_control WHERE company_id = ?", company);
        jdbc.update("INSERT INTO fiscal_xml_sync_control (id, company_id, deleted, created_by, created_date, last_attempt_at,"
                        + " received_events_checked_on, issued_events_checked_on, service_invoices_checked_on)"
                        + " VALUES (?, ?, 0, 'it', ?, ?, ?, ?, ?)", UUID.randomUUID().toString(), company, Timestamp.valueOf(NOW),
                Timestamp.valueOf(COUNTED), java.sql.Date.valueOf(NOW.toLocalDate()), java.sql.Date.valueOf(NOW.toLocalDate()),
                java.sql.Date.valueOf(NOW.toLocalDate()));
        counts(company, "RECEIVED", receivedTotal, receivedImported);
        counts(company, "ISSUED", issuedTotal, issuedImported);
    }

    private void counts(String company, String side, int providerTotal, int imported) {
        jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                        + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by,"
                        + " created_date, deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-11', ?, ?, ?, ?, ?, ?, 'it', ?, 0)",
                UUID.randomUUID().toString(), company, side, java.sql.Date.valueOf(LocalDate.of(2026, 11, 1)),
                java.sql.Date.valueOf(LocalDate.of(2026, 11, 29)), providerTotal, Timestamp.valueOf(COUNTED), imported,
                Timestamp.valueOf(COUNTED), Timestamp.valueOf(NOW));
    }

    /**
     * November closed without a window (CMP-RN-02) and counted once more at {@code closedAt}; December, the current month, has
     * its own window of one day.
     */
    private void closedMonth(String company, String side, int providerTotal, LocalDateTime closedAt) {
        jdbc.update("UPDATE capture_period_counts SET window_start = NULL, window_end = NULL, provider_total = ?, closed_at = ?,"
                        + " provider_counted_at = ?, imported_counted_at = ? WHERE company_id = ? AND side = ? AND document_type = 'NFE'",
                providerTotal, Timestamp.valueOf(closedAt), Timestamp.valueOf(closedAt), Timestamp.valueOf(closedAt), company, side);
        jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                        + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by,"
                        + " created_date, deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-12', ?, ?, 0, ?, 0, ?, 'it', ?, 0)",
                UUID.randomUUID().toString(), company, side, java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)),
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)), Timestamp.valueOf(closedAt), Timestamp.valueOf(closedAt),
                Timestamp.valueOf(closedAt));
    }

    /** The SIEG's total of another type, counted with the NF-e (the row has no window of its own). */
    private void otherCount(String company, String type, String side, int total, LocalDateTime countedAt) {
        jdbc.update("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, provider_total,"
                        + " provider_counted_at, imported_total, created_by, created_date, deleted)"
                        + " VALUES (?, ?, 'SIEG', ?, ?, '2026-11', ?, ?, 0, 'it', ?, 0)", UUID.randomUUID().toString(), company, type,
                side, total, Timestamp.valueOf(countedAt), Timestamp.valueOf(NOW));
    }

    private void notes(String company, String type, String role, int count, String source, String mode, LocalDateTime issuedAt) {
        List<Object[]> documents = new ArrayList<>();
        List<Object[]> sources = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = UUID.randomUUID().toString();
            documents.add(documentArgs(id, company, type, role, issuedAt, source));
            sources.add(new Object[]{UUID.randomUUID().toString(), id, company, source, mode, Timestamp.valueOf(issuedAt),
                    Timestamp.valueOf(issuedAt)});
        }
        jdbc.batchUpdate(DOCUMENT_SQL, documents);
        jdbc.batchUpdate(SOURCE_SQL, sources);
    }

    private String note(String company, String type, String role, LocalDateTime issuedAt, String source, String mode) {
        String id = UUID.randomUUID().toString();
        jdbc.update(DOCUMENT_SQL, documentArgs(id, company, type, role, issuedAt, source));
        source(id, company, source, mode);
        return id;
    }

    private void source(String document, String company, String source, String mode) {
        jdbc.update(SOURCE_SQL, UUID.randomUUID().toString(), document, company, source, mode, Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));
    }

    private static final String DOCUMENT_SQL = "INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model,"
            + " source_system, company_id, xml_file_path, direction, company_role, status, metadata_version, issue_date)"
            + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?, 'xml/ficticio.xml', ?, ?, 'AUTHORIZED', 0, ?)";
    private static final String SOURCE_SQL = "INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode,"
            + " first_seen_at, last_seen_at) VALUES (?, ?, ?, ?, ?, ?, ?)";

    private static Object[] documentArgs(String id, String company, String type, String role, LocalDateTime issuedAt, String source) {
        String model = switch (type) {
            case "NFCE" -> "65";
            case "CTE" -> "57";
            case "NFSE" -> null;
            default -> "55";
        };
        return new Object[]{id, Timestamp.valueOf(NOW), type, model, source, company, "ISSUER".equals(role) ? "OUTBOUND" : "INBOUND",
                role, Timestamp.valueOf(issuedAt)};
    }

    private void removeFirm(String firm) {
        List<String> companies = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        for (String company : companies) {
            for (String table : List.of("fiscal_xml_sync_control", "sefaz_dist_control", "company_certificates",
                    "fiscal_document_sources", "fiscal_documents", "fiscal_document_day_counts", "capture_count_stale", "capture_period_counts", "subscriptions", "users_companies",
                    "capture_stage_status")) {
                jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", company);
            }
        }
        jdbc.update("DELETE FROM capture_read_failures WHERE stream_id IN (SELECT id FROM capture_stream WHERE scope_id = ?)", firm);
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
        String auth = Base64.getEncoder().encodeToString((prefix + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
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

    @FunctionalInterface
    interface Call {
        void run() throws Exception;
    }

    /** SELECT statements the server ran during the call (Com_select, global - the schedulers are off in this test). */
    private long selects(Call call) throws Exception {
        long before = Long.parseLong(String.valueOf(jdbc.queryForMap("SHOW GLOBAL STATUS LIKE 'Com_select'").get("Value")));
        call.run();
        return Long.parseLong(String.valueOf(jdbc.queryForMap("SHOW GLOBAL STATUS LIKE 'Com_select'").get("Value"))) - before;
    }
}
