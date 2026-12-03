package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.integration.nfse.AdnClient;
import br.com.cshub.taxify.integration.nfse.AdnProperties;
import br.com.cshub.taxify.integration.nfse.AdnResponse;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.integration.sefaz.SefazCteDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazCteDistResponse;
import br.com.cshub.taxify.integration.sefaz.SefazDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazDistResponse;
import br.com.cshub.taxify.integration.sefaz.SefazEventClient;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CaptureLeaseRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.CompanyCertificateService;
import br.com.cshub.taxify.service.SefazDistService;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * "Sincronizar agora" em todas as fontes against the local MySQL 8.4 with fake SEFAZ and ADN (never the real ones): the
 * migration's lease columns, the reservation between instances (CT-SNA-04, 05, CA-SNA-03), "Capturar agora" respecting
 * the reservation (CT-SNA-13) and the HTTP contract of the button (CA-SNA-02, 06, 07, 09). Fictitious CNPJ and e-mails.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"sefaz.dist.cron=-", "nfse.adn.cron=-", "taxify.sefaz-cte.cron=-",
        "taxify.sefaz-cte.pause-millis=0", "fiscal-xml.sync.storage-path=target/sync-now-it-xml"})
class SyncNowAllSourcesIntegrationTest {

    static final String ALFA = NsuXmls.E1; // 11.222.333/0001-81, PE
    static final LocalDateTime CREATED = LocalDateTime.of(2026, 12, 1, 9, 0);
    static final String PASSWORD = "SenhaDeTeste2026";
    static final String BASE = "/api/v1";

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    PasswordEncoder passwordEncoder;
    @Autowired
    CompanyRepository companyRepository;
    @Autowired
    CaptureLeaseRepository leases;
    @Autowired
    SefazDistService sefazDistService;
    @Autowired
    CapturePriorityProperties priorityProperties;
    @Autowired
    SefazProperties sefazProperties;
    @Autowired
    SefazCteProperties cteProperties;
    @Autowired
    AdnProperties adnProperties;
    @MockitoBean
    SefazDistClient nfeSefaz;
    @MockitoBean
    SefazEventClient nfeEvents;
    @MockitoBean
    SefazCteDistClient cteSefaz;
    @MockitoBean
    AdnClient adn;
    @MockitoSpyBean
    CompanyCertificateService certificateService;

    final A1Certificate certificate = mock(A1Certificate.class);
    final List<UUID> companies = new ArrayList<>();
    final List<String> users = new ArrayList<>();
    final List<String> firms = new ArrayList<>();
    final String prefix = "itsna" + Integer.toHexString(new java.util.Random().nextInt(0xfffff)) + ".";
    String firmId;
    UUID alfa;

    @BeforeEach
    void fixture() throws Exception {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        reset(nfeSefaz, cteSefaz, adn);
        when(nfeSefaz.fetch(any(), any(), any(), any())).thenReturn(new SefazDistResponse("137", null, "000000000000000",
                "000000000000000", List.of()));
        when(cteSefaz.fetch(any(), any(), any(), any())).thenReturn(new SefazCteDistResponse("137", CteNsu.ZERO, CteNsu.ZERO, List.of()));
        when(adn.fetch(any(), anyString(), anyLong())).thenReturn(new AdnResponse(200, AdnResponse.NONE, List.of(), List.of()));
        doReturn(certificate).when(certificateService).open(any(CompanyCertificate.class));
        sefazProperties.setEnabled(true);
        cteProperties.setEnabled(true);
        adnProperties.setEnabled(true);
        priorityProperties.setAllSourcesEnabled(true);
        firmId = firm();
        alfa = company(firmId, ALFA, "Alfa Ficticia");
        certificate(alfa);
    }

    @AfterEach
    void cleanUp() throws Exception {
        sefazProperties.setEnabled(false);
        cteProperties.setEnabled(false);
        adnProperties.setEnabled(false);
        priorityProperties.setAllSourcesEnabled(false);
        awaitNoLease();
        for (UUID company : companies) {
            String id = company.toString();
            for (int pass = 0; pass < 3; pass++) {
                for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                        + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                    try {
                        jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", id);
                    } catch (DataAccessException ignored) {
                        // a child table first - the next pass
                    }
                }
            }
            String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, id);
            jdbc.update("DELETE FROM companies WHERE id = ?", id);
            jdbc.update("DELETE FROM documents WHERE id = ?", document);
        }
        companies.clear();
        for (String user : users) {
            for (String table : List.of("users_companies", "user_access_profiles", "user_notification_settings")) {
                jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", user);
            }
            String document = jdbc.queryForObject("SELECT document_id FROM users WHERE id = ?", String.class, user);
            jdbc.update("DELETE FROM users WHERE id = ?", user);
            jdbc.update("DELETE FROM documents WHERE id = ?", document);
        }
        users.clear();
        for (String firm : firms) {
            for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
                jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
                jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
            }
            jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        }
        firms.clear();
    }

    // ------------------------------------------------------------------ fixtures

    String firm() {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio Ficticio')",
                id, Timestamp.valueOf(CREATED));
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), id, Timestamp.valueOf(CREATED));
        firms.add(id);
        return id;
    }

    UUID company(String firm, String cnpj, String name) {
        UUID id = UUID.randomUUID();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, Timestamp.valueOf(CREATED), cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, 1, 'PE')", id.toString(), Timestamp.valueOf(CREATED), firm, document, name);
        companies.add(id);
        return id;
    }

    void certificate(UUID company) {
        jdbc.update("INSERT INTO company_certificates (id, company_id, file_path, password_encrypted, valid_until, deleted, created_by,"
                        + " created_date) VALUES (?, ?, 'certificados/ficticio.pfx', 'plain:ficticia', ?, 0, 'it', ?)",
                UUID.randomUUID().toString(), company.toString(), Timestamp.valueOf(LocalDateTime.of(2027, 12, 31, 0, 0)),
                Timestamp.valueOf(CREATED));
    }

    void plan(UUID company, PlanServiceEnum... services) {
        String plan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano', ?)",
                plan, Timestamp.valueOf(CREATED), firmId);
        for (PlanServiceEnum service : services) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", plan, service.name());
        }
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                        + " VALUES (?, 0, ?, 'it', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(),
                Timestamp.valueOf(CREATED), company.toString(), plan);
    }

    String admin(String firm, String login) throws Exception {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CPF')",
                document, Timestamp.valueOf(CREATED), "52998224725");
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'it', 'ADMIN', ?, ?, ?, ?, ?, ?)",
                id, Timestamp.valueOf(CREATED), firm, document, prefix + login, "Pessoa Ficticia " + login,
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        users.add(id);
        String auth = Base64.getEncoder().encodeToString((prefix + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        MvcResult result = mvc.perform(post(BASE + "/auth").contentType(MediaType.APPLICATION_JSON)
                .content("{\"auth\":\"" + auth + "\"}")).andReturn();
        assertThat(result.getResponse().getStatus()).as("login " + login).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    MvcResult call(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + token)).andReturn();
    }

    JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    int leaseRows() {
        Integer nfe = jdbc.queryForObject("SELECT COUNT(*) FROM sefaz_dist_control WHERE lease_owner IS NOT NULL", Integer.class);
        Integer adnRows = jdbc.queryForObject("SELECT COUNT(*) FROM nfse_adn_control WHERE lease_owner IS NOT NULL", Integer.class);
        Integer cte = jdbc.queryForObject("SELECT COUNT(*) FROM sefaz_cte_dist_control WHERE lease_owner IS NOT NULL", Integer.class);
        return nfe + adnRows + cte;
    }

    /** The button's background run ends before the rows are removed. */
    void awaitNoLease() throws InterruptedException {
        for (int i = 0; i < 100 && leaseRows() > 0; i++) {
            Thread.sleep(100);
        }
    }

    Company load(UUID id) {
        return companyRepository.findById(id).orElseThrow();
    }

    // ------------------------------------------------------------------ migration and reservation

    @Test
    void theMigrationAddsNullableLeaseColumnsToBothTables() {
        for (String table : List.of("sefaz_dist_control", "nfse_adn_control")) {
            List<String> nullable = jdbc.queryForList("SELECT CONCAT(column_name, ':', is_nullable, ':', data_type)"
                    + " FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ?"
                    + " AND column_name IN ('lease_owner', 'lease_until') ORDER BY column_name", String.class, table);
            assertThat(nullable).as(table).containsExactly("lease_owner:YES:varchar", "lease_until:YES:datetime");
        }
    }

    @Test
    void manyInstancesAtOnceOnlyOneHoldsTheCompany() throws Exception {
        // CT-SNA-04 at the table: 16 reservations at the same instant, in both tables
        for (CaptureLeaseRepository.Table table : CaptureLeaseRepository.Table.values()) {
            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            leases.ensure(table, alfa, now);
            leases.ensure(table, alfa, now); // idempotent
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(16);
            try {
                List<Future<Boolean>> tries = new ArrayList<>();
                for (int i = 0; i < 16; i++) {
                    String owner = "owner-" + i;
                    Callable<Boolean> attempt = () -> {
                        go.await(5, TimeUnit.SECONDS);
                        return leases.reserve(table, alfa, owner, now, now.plusSeconds(900));
                    };
                    tries.add(pool.submit(attempt));
                }
                go.countDown();
                int won = 0;
                for (Future<Boolean> attempt : tries) {
                    won += attempt.get(10, TimeUnit.SECONDS) ? 1 : 0;
                }
                assertThat(won).as(table.name()).isEqualTo(1);
            } finally {
                pool.shutdownNow();
            }
            String owner = jdbc.queryForObject("SELECT lease_owner FROM " + table.tableName() + " WHERE company_id = ?",
                    String.class, alfa.toString());
            // only the owner renews or gives it back
            assertThat(leases.renew(table, alfa, "someone-else", now.plusSeconds(1800))).isFalse();
            leases.release(table, alfa, "someone-else");
            assertThat(leases.reserve(table, alfa, "late", now.plusSeconds(60), now.plusSeconds(960))).isFalse();
            assertThat(leases.renew(table, alfa, owner, now.plusSeconds(1800))).isTrue();
            leases.release(table, alfa, owner);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table.tableName() + " WHERE company_id = ?"
                    + " AND lease_owner IS NULL AND lease_until IS NULL", Integer.class, alfa.toString())).isEqualTo(1);
        }
    }

    @Test
    void anExpiredReservationIsTakenOver() {
        // CT-SNA-05: the instance holding it went down 1 minute after the lease ended
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        leases.ensure(CaptureLeaseRepository.Table.SEFAZ_NFE, alfa, now);
        assertThat(leases.reserve(CaptureLeaseRepository.Table.SEFAZ_NFE, alfa, "dead", now.minusSeconds(960),
                now.minusSeconds(60))).isTrue();

        assertThat(leases.reserve(CaptureLeaseRepository.Table.SEFAZ_NFE, alfa, "alive", now, now.plusSeconds(900))).isTrue();
        leases.release(CaptureLeaseRepository.Table.SEFAZ_NFE, alfa, "alive");
    }

    @Test
    void twoNfeRunsAtTheSameTimeAskSefazOnce() throws Exception {
        // CA-SNA-03: the scheduler on instance B holds the company while the click on instance A arrives
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(nfeSefaz.fetch(any(), any(), eq(ALFA), any())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            inside.countDown();
            release.await(10, TimeUnit.SECONDS);
            return new SefazDistResponse("137", null, "000000000000000", "000000000000000", List.of());
        });
        Company company = load(alfa);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<SefazDistService.Attempt> a = pool.submit(() -> sefazDistService.attempt(company));
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
            SefazDistService.Attempt second = pool.submit(() -> sefazDistService.attempt(company)).get(10, TimeUnit.SECONDS);
            release.countDown();
            SefazDistService.Attempt first = a.get(10, TimeUnit.SECONDS);
            assertThat(first.result()).isEqualTo(SefazDistService.Result.RAN);
            assertThat(second.result()).isEqualTo(SefazDistService.Result.NOT_RESERVED);
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT lease_owner FROM sefaz_dist_control WHERE company_id = ?", String.class,
                alfa.toString())).isNull();
    }

    @Test
    void capturarAgoraRespectsTheReservationOfTheButton() throws Exception {
        // CT-SNA-13: the panel's click holds the NF-e and the ADN; the company screen's buttons ask nothing again
        plan(alfa, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        cteProperties.setEnabled(false);
        Instant now = Instant.now();
        for (CaptureLeaseRepository.Table table : CaptureLeaseRepository.Table.values()) {
            leases.ensure(table, alfa, now);
            assertThat(leases.reserve(table, alfa, "button", now, now.plusSeconds(900))).isTrue();
        }
        String token = admin(firmId, "admin");

        assertThat(call(post(BASE + "/companies/" + alfa + "/sefaz/capturar"), token).getResponse().getStatus()).isEqualTo(200);
        assertThat(call(post(BASE + "/companies/" + alfa + "/nfse-nacional/capturar"), token).getResponse().getStatus()).isEqualTo(200);

        verify(nfeSefaz, never()).fetch(any(), any(), any(), any());
        verify(adn, never()).fetch(any(), anyString(), anyLong());
        for (CaptureLeaseRepository.Table table : CaptureLeaseRepository.Table.values()) {
            leases.release(table, alfa, "button");
        }
    }

    // ------------------------------------------------------------------ the button

    @Test
    void theButtonAnswersPerSourceAndRunsTheFreeOnesInTheBackground() throws Exception {
        // CA-SNA-02 / CT-SNA-02: the NF-e waits (next_query_at in 52 min, stored in the JVM's zone as the service does),
        // the CT-e and the ADN start; the SIEG capture is off in the tests
        plan(alfa, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        LocalDateTime nextQuery = LocalDateTime.now().plusMinutes(52).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("INSERT INTO sefaz_dist_control (id, company_id, ult_nsu, next_query_at, deleted, created_by, created_date)"
                + " VALUES (?, ?, '000000000000000', ?, 0, 'it', ?)", UUID.randomUUID().toString(), alfa.toString(),
                Timestamp.valueOf(nextQuery), Timestamp.valueOf(CREATED));
        String token = admin(firmId, "admin");

        MvcResult result = call(post(BASE + "/capture-panel/companies/" + alfa + "/sync-now"), token);

        assertThat(result.getResponse().getStatus()).isEqualTo(202);
        JsonNode answer = body(result);
        assertThat(answer.get("requestId").isNull()).isTrue();
        JsonNode sources = answer.get("sources");
        assertThat(sources).hasSize(4);
        assertThat(sources.get(0).get("source").asText()).isEqualTo("SIEG");
        assertThat(sources.get(0).get("status").asText()).isEqualTo("NOT_APPLICABLE");
        assertThat(sources.get(0).get("notApplicableReason").asText()).isEqualTo("SOURCE_DISABLED");
        assertThat(sources.get(1).get("source").asText()).isEqualTo("SEFAZ_NFE");
        assertThat(sources.get(1).get("status").asText()).isEqualTo("WAITING");
        OffsetDateTime retryAt = OffsetDateTime.parse(sources.get(1).get("retryAt").asText());
        assertThat(retryAt.getOffset().getId()).isEqualTo("-03:00");
        assertThat(retryAt.toInstant()).isEqualTo(nextQuery.atZone(ZoneId.systemDefault()).toInstant());
        assertThat(sources.get(2).get("status").asText()).isEqualTo("STARTED");
        assertThat(sources.get(3).get("status").asText()).isEqualTo("STARTED");
        assertThat(sources.get(2).has("code")).isTrue();

        verify(cteSefaz, timeout(10_000)).fetch(any(), eq("PE"), eq(ALFA), any());
        verify(adn, timeout(10_000)).fetch(any(), eq(ALFA), anyLong());
        verify(nfeSefaz, never()).fetch(any(), any(), any(), any());
        awaitNoLease();
        assertThat(leaseRows()).isZero();
        // the wait of the NF-e was never touched
        assertThat(jdbc.queryForObject("SELECT next_query_at FROM sefaz_dist_control WHERE company_id = ?", Timestamp.class,
                alfa.toString()).toLocalDateTime()).isEqualTo(nextQuery);
    }

    @Test
    void nothingApplicableIs409WithTheLines() throws Exception {
        // CA-SNA-06: no plan at all
        String token = admin(firmId, "admin");

        MvcResult result = call(post(BASE + "/capture-panel/companies/" + alfa + "/sync-now"), token);

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        JsonNode error = body(result);
        assertThat(error.get("code").asText()).isEqualTo("error.capture.syncnow.nothing.applicable");
        assertThat(error.get("sources")).hasSize(4);
        assertThat(error.get("sources").get(3).get("notApplicableReason").asText()).isEqualTo("NOT_IN_PLAN");
        assertThat(leaseRows()).isZero();
    }

    @Test
    void anotherFirmsCompanyIs404AndNothingIsReserved() throws Exception {
        // CA-SNA-07
        plan(alfa, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        String other = firm();
        String token = admin(other, "outro");

        MvcResult result = call(post(BASE + "/capture-panel/companies/" + alfa + "/sync-now"), token);

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(result).get("code").asText()).isEqualTo("error.Company.not.found");
        for (String table : List.of("sefaz_dist_control", "nfse_adn_control", "sefaz_cte_dist_control")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE company_id = ?", Integer.class,
                    alfa.toString())).as(table).isZero();
        }
    }

    @Test
    void withTheSwitchOffTheAnswerHasNoSources() throws Exception {
        // CA-SNA-09: the SIEG capture is off in the tests - the 503 of today, no sources, nothing dispatched
        priorityProperties.setAllSourcesEnabled(false);
        plan(alfa, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION);
        String token = admin(firmId, "admin");

        MvcResult result = call(post(BASE + "/capture-panel/companies/" + alfa + "/sync-now"), token);

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(body(result).get("code").asText()).isEqualTo("error.capture.priority.unavailable");
        assertThat(body(result).has("sources")).isFalse();
        verify(nfeSefaz, never()).fetch(any(), any(), any(), any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sefaz_dist_control WHERE company_id = ?", Integer.class,
                alfa.toString())).isZero();
    }

    @Test
    void thePanelTellsTheFrontWhetherTheSwitchIsOn() throws Exception {
        String token = admin(firmId, "admin");
        assertThat(body(call(get(BASE + "/capture-panel"),
                token)).get("syncNowAllSources").asBoolean()).isTrue();
        priorityProperties.setAllSourcesEnabled(false);
        assertThat(body(call(get(BASE + "/capture-panel"),
                token)).get("syncNowAllSources").asBoolean()).isFalse();
    }
}
