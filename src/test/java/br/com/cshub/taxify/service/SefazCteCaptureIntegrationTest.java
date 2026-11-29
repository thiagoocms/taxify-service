package br.com.cshub.taxify.service;

import br.com.cshub.taxify.dto.fiscalxml.FiscalXmlTotalsDTO;
import br.com.cshub.taxify.dto.fiscalxml.XmlSearchFilterDTO;
import br.com.cshub.taxify.repository.FiscalDocumentSourceQueryRepository;
import java.time.LocalDate;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.integration.sefaz.SefazDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazDistResponse;
import br.com.cshub.taxify.integration.sefaz.SefazEventClient;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.integration.sefaz.SefazCteDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazCteDistResponse;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.fiscaldocument.TransportDocumentQueryService;
import br.com.cshub.taxify.support.CteXmls;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * The CT-e of the SEFAZ against the local MySQL with a fake SEFAZ (Q-CTD-01 in part): CA-CTD-04, 05, 08, 14 and CT-08 to
 * 12, 14, 24 - the common persistence with the origin SEFAZ_DFE/CURSOR, the dedupe with SIEG, the discards, the carried
 * NF-e and the logs. Never the real SEFAZ; fictitious CNPJ and documents only.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.sefaz-cte.enabled=true", "taxify.sefaz-cte.cron=-", "taxify.sefaz-cte.pause-millis=0",
        "fiscal-xml.sync.storage-path=target/cte-sefaz-it-xml", "taxify.cte.reparse-enabled=false",
        "taxify.cte.link-enabled=false"})
@ExtendWith(OutputCaptureExtension.class)
class SefazCteCaptureIntegrationTest {

    static final String E1 = NsuXmls.E1;          // 11.222.333/0001-81, head office in PE
    static final String E1_BRANCH = "11222333000262";
    static final String CARRIER = NsuXmls.OUTSIDER;
    static final String OTHER = NsuXmls.OTHER;
    static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 29, 10, 0);
    static final String DH = "2026-11-20T10:00:00-03:00";
    static final Path STORAGE = Path.of("target/cte-sefaz-it-xml");
    private static final Pattern CNPJ_OR_KEY = Pattern.compile("\\d{14}");

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    SefazCteDistService service;
    @Autowired
    CompanyRepository companyRepository;
    @Autowired
    FiscalXmlIntegrationService ingestion;
    @Autowired
    TransportDocumentQueryService transportQueries;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    PasswordEncoder passwordEncoder;
    @Autowired
    SefazCteProperties cteProperties;
    @MockitoBean
    SefazCteDistClient sefaz;
    /** The NF-e of "Capturar agora" runs too - against a fake as well, never the real SEFAZ. */
    @MockitoBean
    SefazDistClient nfeSefaz;
    @MockitoBean
    SefazEventClient nfeEvents;
    @MockitoSpyBean
    CompanyCertificateService certificateService;
    @MockitoSpyBean
    FiscalDocumentSourceQueryRepository sourceQueries;
    @Autowired
    FiscalXmlQueryService noteQueries;

    String firmId;
    UUID e1;
    UUID e2;
    final List<UUID> companies = new ArrayList<>();
    final List<String> users = new ArrayList<>();
    final String prefix = "itctd" + Integer.toHexString(new java.util.Random().nextInt(0xfffff)) + ".";
    final A1Certificate certificate = mock(A1Certificate.class);

    @BeforeEach
    void fixture() throws Exception {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        reset(sefaz, nfeSefaz);
        cteProperties.setEnabled(true);
        when(nfeSefaz.fetch(any(), any(), any(), any())).thenReturn(new SefazDistResponse("137", null, "000000000000000",
                "000000000000000", List.of()));
        firmId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio CTe SEFAZ')",
                firmId, Timestamp.valueOf(NOW));
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), firmId, Timestamp.valueOf(NOW));
        e1 = company(E1, "Industria Ficticia");
        e2 = company(NsuXmls.E2, "Tomadora Ficticia");
        certificate(e1);
        certificate(e2);
        // the certificate file is never read: the fake SEFAZ needs no TLS
        doReturn(certificate).when(certificateService).open(any(CompanyCertificate.class));
    }

    UUID company(String cnpj, String name) {
        UUID id = UUID.randomUUID();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, Timestamp.valueOf(NOW), cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, 1, 'PE')", id.toString(), Timestamp.valueOf(NOW), firmId, document, name);
        companies.add(id);
        return id;
    }

    void certificate(UUID company) {
        jdbc.update("INSERT INTO company_certificates (id, company_id, file_path, password_encrypted, valid_until, deleted, created_by,"
                        + " created_date) VALUES (?, ?, 'certificados/ficticio.pfx', 'plain:ficticia', ?, 0, 'it', ?)",
                UUID.randomUUID().toString(), company.toString(), Timestamp.valueOf(LocalDateTime.of(2027, 12, 31, 0, 0)),
                Timestamp.valueOf(NOW));
    }

    @AfterEach
    void cleanUp() {
        if (firmId == null) {
            return;
        }
        for (UUID company : companies) {
            String id = company.toString();
            jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", id);
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", id);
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
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firmId)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
        }
        jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firmId);
        cteProperties.setEnabled(true);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firmId);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firmId);
        firmId = null;
    }

    Company load(UUID id) {
        return companyRepository.findById(id).orElseThrow();
    }

    static SefazCteDistResponse batch(String cStat, long ult, long max, byte[]... xmls) {
        List<SefazCteDistResponse.Document> documents = new ArrayList<>();
        for (int i = 0; i < xmls.length; i++) {
            documents.add(new SefazCteDistResponse.Document(String.format("%015d", ult - xmls.length + i + 1), "procCTe_v4.00.xsd",
                    xmls[i]));
        }
        return new SefazCteDistResponse(cStat, new CteNsu(ult), new CteNsu(max), documents);
    }

    void answer(String cnpj, long from, SefazCteDistResponse response) throws Exception {
        when(sefaz.fetch(eq(certificate), eq("PE"), eq(cnpj), eq(new CteNsu(from)))).thenReturn(response);
    }

    Map<String, Object> cteRow(UUID company, String key) {
        return jdbc.queryForMap("SELECT id, status, company_role, cte_is_sender, cte_is_taker, total_amount, source_system"
                + " FROM fiscal_documents WHERE company_id = ? AND access_key = ? AND document_type = 'CTE'", company.toString(), key);
    }

    List<String> sources(Object documentId) {
        return jdbc.queryForList("SELECT CONCAT(source, '/', retrieval_mode) FROM fiscal_document_sources WHERE document_id = ?"
                + " ORDER BY first_seen_at, source", String.class, documentId);
    }

    long files(UUID company) {
        if (!Files.exists(STORAGE)) {
            return 0;
        }
        try (Stream<Path> paths = Files.walk(STORAGE)) {
            return paths.filter(Files::isRegularFile).filter(path -> path.toString().contains(company.toString())).count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void storesTheCteWithRolesTheEventsAndTheOriginInOneTransactionWithTheNsu(CapturedOutput output) throws Exception {
        // CA-CTD-04 / CT-08: K1 (E1 taker by toma4), K2 (E1 sender and taker by toma3 = 0), K3 taker; K1 canceled; an event
        byte[] k1 = NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 1, List.of());
        byte[] k2 = NsuXmls.cte("57", CARRIER, E1, OTHER, "0", null, DH, 2, List.of());
        byte[] k3 = NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 3, List.of());
        String key1 = NsuXmls.key(CARRIER, "2611", "57", 1);
        String key2 = NsuXmls.key(CARRIER, "2611", "57", 2);
        String key3 = NsuXmls.key(CARRIER, "2611", "57", 3);
        answer(E1, 0, batch("138", 5, 5, k1, k2, k3, CteXmls.cancellation(key1, CARRIER, "2026-11-21T09:00:00-03:00"),
                CteXmls.cancellation(key3, CARRIER, "2026-11-21T09:30:00-03:00")));

        SefazCteDistService.Outcome outcome = service.capture(load(e1), 20);

        assertThat(outcome.counters().newDocuments()).isEqualTo(3);
        assertThat(outcome.counters().events()).isEqualTo(2);
        Map<String, Object> first = cteRow(e1, key1);
        assertThat(first.get("status")).isEqualTo("CANCELED");
        // CTD-RN-22: the CT-e cancellation never enters the notes' audit trail
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE company_id = ?", Integer.class, e1.toString()))
                .isZero();
        assertThat(first.get("company_role")).isEqualTo("TAKER");
        Map<String, Object> second = cteRow(e1, key2);
        assertThat(second.get("cte_is_sender")).isEqualTo(true);
        assertThat(second.get("cte_is_taker")).isEqualTo(true);
        assertThat(second.get("company_role")).isEqualTo("TAKER");
        assertThat(sources(second.get("id"))).containsExactly("SEFAZ_DFE/CURSOR");
        assertThat(second.get("source_system")).isEqualTo("SEFAZ_DFE");
        assertThat(jdbc.queryForObject("SELECT ult_nsu FROM sefaz_cte_dist_control WHERE company_id = ?", String.class, e1.toString()))
                .isEqualTo("000000000000005");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM capture_runs WHERE company_id = ? AND service = 'SEFAZ_CTE_DIST'"
                + " AND status = 'OK' AND detail IS NULL AND new_documents = 3", Integer.class, e1.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT last_outcome FROM capture_stage_status WHERE company_id = ? AND stage = 'SEFAZ_CTE_DIST'",
                String.class, e1.toString())).isEqualTo("SUCCESS");
        // CT-24 / CA-CTD-14: the capture's log lines carry no CNPJ nor key
        output.getAll().lines().filter(line -> line.contains("sefaz.cte")).forEach(line ->
                assertThat(CNPJ_OR_KEY.matcher(line).find()).as(line).isFalse());
    }

    @Test
    void aCteAlreadyStoredBySiegOnlyGainsTheSefazOrigin() throws Exception {
        // CA-CTD-05 / CT-11
        byte[] k1 = NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 11, List.of());
        String key = NsuXmls.key(CARRIER, "2611", "57", 11);
        ingestion.importManual(e1.toString(), k1);
        jdbc.update("UPDATE fiscal_document_sources SET source = 'SIEG', retrieval_mode = 'NSU', first_seen_at = ?"
                + " WHERE company_id = ?", Timestamp.valueOf(LocalDateTime.of(2026, 11, 20, 8, 0)), e1.toString());
        Object total = cteRow(e1, key).get("total_amount");
        answer(E1, 0, batch("138", 1, 1, k1));

        SefazCteDistService.Outcome outcome = service.capture(load(e1), 20);

        assertThat(outcome.counters().newDocuments()).isZero();
        assertThat(outcome.counters().knownDocuments()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ? AND access_key = ?", Integer.class,
                e1.toString(), key)).isEqualTo(1);
        Map<String, Object> row = cteRow(e1, key);
        assertThat(row.get("total_amount")).isEqualTo(total);
        assertThat(sources(row.get("id"))).containsExactly("SIEG/NSU", "SEFAZ_DFE/CURSOR");
    }

    @Test
    void discardsLeaveNothingBehindAndTheNsuMoves() throws Exception {
        // CT-09 / CA-CTD-08: CT-e OS, event of a model 67 key, GTV-e, CT-e Simplificado and a CT-e with E1 only in autXML
        byte[] cteOs = NsuXmls.cte("67", CARRIER, E1, OTHER, "0", null, DH, 21, List.of());
        byte[] event67 = CteXmls.cancellation(NsuXmls.key(CARRIER, "2611", "67", 21), CARRIER, DH);
        byte[] gtve = gtve();
        byte[] simplified = simplified();
        byte[] onlyAutXml = CteXmls.withAutXml(NsuXmls.cte("57", CARRIER, OTHER, OTHER, "0", null, DH, 22, List.of()), E1);
        answer(E1, 0, batch("138", 5, 5, cteOs, event67, gtve, simplified, onlyAutXml));

        SefazCteDistService.Outcome outcome = service.capture(load(e1), 20);

        assertThat(outcome.counters().unsupported()).isEqualTo(4);
        assertThat(outcome.counters().notParticipant()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, e1.toString()))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_events WHERE company_id = ?", Integer.class, e1.toString()))
                .isZero();
        assertThat(files(e1)).isZero();
        assertThat(jdbc.queryForMap("SELECT ult_nsu, last_unsupported, last_not_participant, last_status FROM sefaz_cte_dist_control"
                + " WHERE company_id = ?", e1.toString())).containsEntry("ult_nsu", "000000000000005")
                .containsEntry("last_unsupported", 4).containsEntry("last_not_participant", 1)
                .containsEntry("last_status", "SEM_MOVIMENTO");
    }

    @Test
    void theCarriedNoteIsLinkedAndTheNinesMaskIsIgnored() throws Exception {
        // CT-10
        byte[] note = NsuXmls.nfe(OTHER, E1, DH, 31);
        String noteKey = NsuXmls.key(OTHER, "2611", "55", 31);
        ingestion.importManual(e1.toString(), note);
        String nines = "9".repeat(44);
        byte[] k3 = NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 32, List.of(noteKey, nines));
        answer(E1, 0, batch("138", 1, 1, k3));

        service.capture(load(e1), 20);

        Object cteId = cteRow(e1, NsuXmls.key(CARRIER, "2611", "57", 32)).get("id");
        List<Map<String, Object>> references = jdbc.queryForList("SELECT referenced_access_key, referenced_document_id"
                + " FROM fiscal_document_references WHERE document_id = ?", cteId);
        assertThat(references).hasSize(1);
        assertThat(references.getFirst().get("referenced_access_key")).isEqualTo(noteKey);
        assertThat(references.getFirst().get("referenced_document_id")).isNotNull();
    }

    @Test
    void theSameKeyInTwoCompaniesIsOneRowEachWithItsOwnRole() throws Exception {
        // CT-12: K4 with E1 sender and E2 taker; each reads its own NSU with its own CNPJ
        byte[] k4 = NsuXmls.cte("57", CARRIER, E1, OTHER, null, NsuXmls.E2, DH, 41, List.of());
        String key = NsuXmls.key(CARRIER, "2611", "57", 41);
        answer(E1, 0, batch("138", 1, 1, k4));
        answer(NsuXmls.E2, 0, batch("138", 7, 7, k4));

        service.capture(load(e1), 20);
        service.capture(load(e2), 20);

        assertThat(cteRow(e1, key).get("company_role")).isEqualTo("SENDER");
        assertThat(cteRow(e2, key).get("company_role")).isEqualTo("TAKER");
        assertThat(jdbc.queryForObject("SELECT ult_nsu FROM sefaz_cte_dist_control WHERE company_id = ?", String.class, e2.toString()))
                .isEqualTo("000000000000007");
    }

    @Test
    void aLostLeaseRollsTheWholeBatchBack() throws Exception {
        // CT-14: while SEFAZ answers, the other instance takes the company (its lease expired)
        byte[] k5 = NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 51, List.of());
        when(sefaz.fetch(eq(certificate), eq("PE"), eq(E1), eq(CteNsu.ZERO))).thenAnswer(invocation -> {
            jdbc.update("UPDATE sefaz_cte_dist_control SET lease_owner = 'instance-b' WHERE company_id = ?", e1.toString());
            return batch("138", 1, 1, k5);
        });

        SefazCteDistService.Outcome outcome = service.capture(load(e1), 20);

        assertThat(outcome.counters().lostLease()).isEqualTo(1);
        assertThat(outcome.failure()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, e1.toString()))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT ult_nsu FROM sefaz_cte_dist_control WHERE company_id = ?", String.class, e1.toString()))
                .isEqualTo("000000000000000");
        assertThat(files(e1)).isZero();
    }

    static byte[] gtve() {
        String key = NsuXmls.key(CARRIER, "2611", "64", 23);
        return ("<GTVeProc xmlns=\"http://www.portalfiscal.inf.br/cte\" versao=\"4.00\"><GTVe><infCte Id=\"CTe" + key + "\" versao=\"4.00\">"
                + "<ide><mod>64</mod><dhEmi>" + DH + "</dhEmi></ide><emit><CNPJ>" + CARRIER + "</CNPJ></emit><rem><CNPJ>" + E1
                + "</CNPJ></rem></infCte></GTVe></GTVeProc>").getBytes(StandardCharsets.UTF_8);
    }

    static byte[] simplified() {
        String key = NsuXmls.key(CARRIER, "2611", "57", 24);
        return ("<cteSimpProc xmlns=\"http://www.portalfiscal.inf.br/cte\" versao=\"4.00\"><CTeSimp><infCte Id=\"CTe" + key
                + "\" versao=\"4.00\"><ide><mod>57</mod><tpCTe>5</tpCTe><dhEmi>" + DH + "</dhEmi></ide><emit><CNPJ>" + CARRIER
                + "</CNPJ></emit><toma><CNPJ>" + E1 + "</CNPJ></toma></infCte></CTeSimp></cteSimpProc>")
                .getBytes(StandardCharsets.UTF_8);
    }

    // ================================================================== plan, users and HTTP (fictitious)

    static final String PASSWORD = "SenhaDeTeste2026";

    void sefazPlan(UUID... companiesWithPlan) {
        String plan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano SEFAZ', ?)",
                plan, Timestamp.valueOf(NOW), firmId);
        for (PlanServiceEnum service : List.of(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION)) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", plan, service.name());
        }
        for (UUID company : companiesWithPlan) {
            jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                    + " VALUES (?, 0, ?, 'it', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(), Timestamp.valueOf(NOW),
                    company.toString(), plan);
        }
    }

    String user(String login, String profile, UUID... portfolio) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CPF')",
                document, Timestamp.valueOf(NOW), "52998224725");
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'it', ?, ?, ?, ?, ?, ?, ?)",
                id, Timestamp.valueOf(NOW), "FISCAL".equals(profile) ? "EMPLOYEE" : profile, firmId, document, prefix + login,
                "Pessoa Ficticia " + login, login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if ("FISCAL".equals(profile)) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, 'FISCAL')", id);
        }
        for (UUID company : portfolio) {
            jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by)"
                    + " VALUES (?, ?, 'MEMBER', 0, ?, 'it')", id, company.toString(), Timestamp.valueOf(NOW));
        }
        users.add(id);
        return id;
    }

    String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((prefix + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        MvcResult result = mvc.perform(post("/api/v1/auth").contentType(MediaType.APPLICATION_JSON)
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

    // ================================================================== B-CTD-04: the button and two instances

    @Test
    void theButtonCapturesTheCteAfterTheNfeAndShowsTheBlock() throws Exception {
        sefazPlan(e1);
        user("admin", "ADMIN");
        String admin = token("admin");
        byte[] k1 = NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 61, List.of());
        answer(E1, 0, batch("138", 1, 1, k1));

        MvcResult result = call(post("/api/v1/companies/" + e1 + "/sefaz/capturar"), admin);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode cte = body(result).get("cte");
        assertThat(cte.get("enabled").asBoolean()).isTrue();
        assertThat(cte.get("lastStatus").asText()).isEqualTo("OK");
        assertThat(cte.get("lastNewDocuments").asInt()).isEqualTo(1);
        assertThat(cte.get("nextQueryAt").asText()).endsWith("-03:00");
        assertThat(cte.get("failureCode").isNull()).isTrue();
        verify(nfeSefaz).fetch(any(), eq("PE"), eq(E1), any());
        verify(sefaz).fetch(certificate, "PE", E1, CteNsu.ZERO);

        // CT-23 / CA-CTD-06: in SEFAZ's wait the button runs the NF-e only; the block shows the next query
        reset(sefaz);
        MvcResult again = call(post("/api/v1/companies/" + e1 + "/sefaz/capturar"), admin);
        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        verify(sefaz, never()).fetch(any(), any(), any(), any());
        assertThat(body(again).get("cte").get("nextQueryAt").asText()).isEqualTo(cte.get("nextQueryAt").asText());
    }

    @Test
    void theButtonWithTheChannelOffLeavesTheCteAlone() throws Exception {
        // CA-CTD-03: the NF-e as today, no CT-e call, the NSU stays
        sefazPlan(e1);
        user("admin", "ADMIN");
        cteProperties.setEnabled(false);

        MvcResult result = call(post("/api/v1/companies/" + e1 + "/sefaz/capturar"), token("admin"));

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(result).get("cte").get("enabled").asBoolean()).isFalse();
        verify(sefaz, never()).fetch(any(), any(), any(), any());
        verify(nfeSefaz).fetch(any(), any(), any(), any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sefaz_cte_dist_control WHERE company_id = ?", Integer.class,
                e1.toString())).isZero();
    }

    @Test
    void aFailureShowsOnlyTheCodeAndTheTextOfTheTaxify() throws Exception {
        sefazPlan(e1);
        user("admin", "ADMIN");
        answer(E1, 0, new SefazCteDistResponse("215", null, null, List.of()));

        JsonNode cte = body(call(post("/api/v1/companies/" + e1 + "/sefaz/capturar"), token("admin"))).get("cte");

        assertThat(cte.get("lastStatus").asText()).isEqualTo("ERRO");
        assertThat(cte.get("failureCode").asText()).isEqualTo("SEFAZ_REJECTED");
        assertThat(cte.get("failureMessage").asText()).isEqualTo("A SEFAZ recusou a consulta (cStat 215).");
    }

    @Test
    void twoInstancesAtTheSameMinuteCallSefazOnce() throws Exception {
        // CA-CTD-09 / CT-13
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(sefaz.fetch(any(), any(), eq(E1), any())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            inside.countDown();
            release.await(10, TimeUnit.SECONDS);
            return new SefazCteDistResponse("137", CteNsu.ZERO, CteNsu.ZERO, List.of());
        });
        Company company = load(e1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<SefazCteDistService.Outcome> a = pool.submit(() -> service.capture(company, 20));
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
            Future<SefazCteDistService.Outcome> b = pool.submit(() -> service.capture(company, 20));
            SefazCteDistService.Outcome second = b.get(10, TimeUnit.SECONDS);
            release.countDown();
            SefazCteDistService.Outcome first = a.get(10, TimeUnit.SECONDS);
            assertThat(first.result()).isEqualTo(SefazCteDistService.Result.RAN);
            assertThat(second.result()).isEqualTo(SefazCteDistService.Result.NOT_RESERVED);
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    // ================================================================== B-CTD-05: the panel and the CT-e screens

    @Test
    void thePanelShowsTheCteChannelItsStageAndTheLastCteByOrigin() throws Exception {
        // CTD-RN-21: SEFAZ_CTE in channels, SEFAZ_CTE_DIST in stages, lastDocuments.cte by origin
        sefazPlan(e1);
        user("admin", "ADMIN");
        String admin = token("admin");
        answer(E1, 0, batch("138", 1, 1, NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 71, List.of())));
        service.capture(load(e1), 20);

        JsonNode detail = body(call(get("/api/v1/capture-panel/companies/" + e1), admin));

        JsonNode channel = detail.get("channels").get("SEFAZ_CTE");
        assertThat(channel.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(channel.get("lastStatus").asText()).isEqualTo("OK");
        assertThat(channel.get("lastRunAt").asText()).endsWith("-03:00");
        assertThat(channel.get("nextQueryAt").asText()).endsWith("-03:00");
        assertThat(channel.get("certificate").get("present").asBoolean()).isTrue();
        assertThat(detail.get("stages").findValuesAsString("stage")).contains("SEFAZ_CTE_DIST");
        assertThat(detail.get("lastDocuments").get("cte").get("SEFAZ_DFE").isNull()).isFalse();
        assertThat(detail.get("lastDocuments").get("cte").get("SIEG").isNull()).isTrue();
        assertThat(detail.toString()).doesNotContain(E1);
    }

    @Test
    void withoutCertificateTheChannelIsNotConfiguredAndCounted() throws Exception {
        // CA-CTD-13: E3 without its own certificate nor the head office's
        UUID e3 = company(NsuXmls.E3, "Sem Certificado Ficticia");
        sefazPlan(e1, e3);
        user("admin", "ADMIN");
        String admin = token("admin");

        JsonNode panel = body(call(get("/api/v1/capture-panel"), admin));
        JsonNode detail = body(call(get("/api/v1/capture-panel/companies/" + e3), admin));
        JsonNode filtered = body(call(get("/api/v1/capture-panel").param("canal", "SEFAZ_CTE").param("missingCertificate", "true"), admin));

        assertThat(detail.get("channels").get("SEFAZ_CTE").get("status").asText()).isEqualTo("NOT_CONFIGURED");
        assertThat(panel.get("summary").get("missingCertificate").get("sefazCte").asLong()).isEqualTo(1);
        assertThat(panel.get("summary").get("missingCertificate").get("companies").asLong()).isEqualTo(1);
        assertThat(filtered.get("page").get("content").findValuesAsString("companyId")).containsExactly(e3.toString());
        // e1 has a certificate and was never read: NUNCA_TENTADA, and it counts in the company's situation (P-CTD-03)
        assertThat(body(call(get("/api/v1/capture-panel/companies/" + e1), admin)).get("channels").get("SEFAZ_CTE")
                .get("status").asText()).isEqualTo("NUNCA_TENTADA");
    }

    @Test
    void withTheChannelOffThePanelSaysSo() throws Exception {
        // CA-CTD-03 / CTD-RN-02
        sefazPlan(e1);
        user("admin", "ADMIN");
        cteProperties.setEnabled(false);

        JsonNode channel = body(call(get("/api/v1/capture-panel/companies/" + e1), token("admin"))).get("channels").get("SEFAZ_CTE");

        assertThat(channel.get("status").asText()).isEqualTo("FORA_DO_PLANO");
        assertThat(channel.get("reason").asText()).isEqualTo("Captura de CT-e pela SEFAZ desligada");
    }

    @Test
    void theCteScreensShowTheOriginsFilterByOneAndKeepThePortfolio() throws Exception {
        // CA-CTD-11, CT-17, CT-18, CT-19
        byte[] note = NsuXmls.nfe(OTHER, E1, DH, 81);
        String noteKey = NsuXmls.key(OTHER, "2611", "55", 81);
        ingestion.importManual(e1.toString(), note);
        byte[] k1 = NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 82, List.of(noteKey));
        byte[] k6 = NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 83, List.of());
        ingestion.importManual(e1.toString(), k1);
        jdbc.update("UPDATE fiscal_document_sources s JOIN fiscal_documents d ON d.id = s.document_id SET s.source = 'SIEG',"
                + " s.retrieval_mode = 'NSU', s.first_seen_at = ? WHERE d.company_id = ? AND d.document_type = 'CTE'",
                Timestamp.valueOf(LocalDateTime.of(2026, 11, 20, 8, 0)), e1.toString());
        ingestion.importManual(e1.toString(), k6);
        answer(E1, 0, batch("138", 1, 1, k1));
        service.capture(load(e1), 20);
        user("admin", "ADMIN");
        user("fiscal", "FISCAL", e2);
        String admin = token("admin");
        String query = "?companyId=" + e1 + "&issuedFrom=2026-11-01&issuedTo=2026-11-30";

        reset(sourceQueries);
        JsonNode all = body(call(get("/api/v1/transport-documents" + query), admin));
        JsonNode bySefaz = body(call(get("/api/v1/transport-documents" + query + "&source=SEFAZ_DFE"), admin));
        MvcResult invalid = call(get("/api/v1/transport-documents" + query + "&source=XYZ"), admin);

        assertThat(all.get("totalElements").asInt()).isEqualTo(2);
        verify(sourceQueries, org.mockito.Mockito.times(2)).originsOf(any());
        assertThat(bySefaz.get("totalElements").asInt()).isEqualTo(1);
        JsonNode first = bySefaz.get("content").get(0);
        assertThat(first.get("number").asText()).isEqualTo("82");
        assertThat(first.get("sources").findValuesAsString("source")).containsExactly("SIEG", "SEFAZ_DFE");
        assertThat(first.get("sources").get(0).get("mode").asText()).isEqualTo("NSU");
        assertThat(first.get("sources").get(0).get("firstSeenAt").asText()).isEqualTo("2026-11-20T08:00:00-03:00");
        assertThat(invalid.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(invalid).get("code").asText()).isEqualTo("error.transport.filter.invalid");
        assertThat(body(invalid).get("invalidField").asText()).isEqualTo("source");

        String id = first.get("id").asText();
        assertThat(body(call(get("/api/v1/transport-documents/" + id), admin)).get("sources").size()).isEqualTo(2);
        String noteId = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND access_key = ?", String.class,
                e1.toString(), noteKey);
        JsonNode ofNote = body(call(get("/api/v1/integrations/xmls/" + noteId + "/transport-documents"), admin));
        assertThat(ofNote.get(0).get("sources").findValuesAsString("source")).containsExactly("SIEG", "SEFAZ_DFE");
        // CT-17: a FISCAL with only E2 in the portfolio
        assertThat(call(get("/api/v1/transport-documents/" + id), token("fiscal")).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void theCteOfTheSefazChangesNoTotal() throws Exception {
        // CA-CTD-12 / CT-22: the note cards of E1 before and after 2 CT-e from SEFAZ
        ingestion.importManual(e1.toString(), NsuXmls.nfe(OTHER, E1, DH, 91));
        XmlSearchFilterDTO filter = new XmlSearchFilterDTO(e1.toString(), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), null,
                null, null, null, null, null, null, null, null, null, null);
        FiscalXmlTotalsDTO before = noteQueries.totals(filter);
        answer(E1, 0, batch("138", 2, 2, NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 92, List.of()),
                NsuXmls.cte("57", CARRIER, OTHER, OTHER, null, E1, DH, 93, List.of())));

        assertThat(service.capture(load(e1), 20).counters().newDocuments()).isEqualTo(2);

        assertThat(noteQueries.totals(filter)).isEqualTo(before);
    }
}
