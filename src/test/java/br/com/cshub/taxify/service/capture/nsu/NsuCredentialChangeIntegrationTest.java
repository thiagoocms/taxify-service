package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.NsuHealthReason;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.service.integration.IntegrationKeyVault;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-N2-07 in the NSU cycle, against the local MySQL with a fake SIEG and a fictitious CERT_ENCRYPTION_KEY (CA-N2-17,
 * CT-N2-18, 19; N2-RN-18 c): a changed key resets the stream before any batch, expires the old account's read failures,
 * takes the firm out of NSU back to the parallel and keeps the health in ATTENTION; an old stream only records its first
 * fingerprint; a 401 in the cycle marks the key INVALID. Fictitious firm and keys; only with DB_HOST=localhost.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.secrets.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "taxify.integration-key.backfill-on-startup=false",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "taxify.sieg-nsu.start-margin-min=2",
        "taxify.sieg-nsu.rate-limited-retries=0", "fiscal-xml.sync.storage-path=target/nsu-credential-xml",
        "taxify.cte.link-enabled=false", "taxify.cte.reparse-enabled=false"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NsuCredentialChangeIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 27, 10, 0);
    private static final String KEY_1 = "chave-ficticia-0001-abcdef";
    private static final String KEY_2 = "chave-ficticia-0002-123456";

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock credentialTestClock() {
            return new MutableClock(NOW);
        }

        @Bean
        @Primary
        FakeCursorProvider credentialTestProvider() {
            return new FakeCursorProvider();
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FakeCursorProvider sieg;
    @Autowired
    private NsuCaptureService captureService;
    @Autowired
    private NsuModeService modeService;
    @Autowired
    private NsuHealthService healthService;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @Autowired
    private IntegrationKeyVault vault;
    @Autowired
    private MutableClock clock;

    private UUID firmId;
    private UUID company;

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        clock.set(NOW);
        sieg.reset();
        firmId = UUID.randomUUID();
        Timestamp created = Timestamp.valueOf(NOW.minusDays(60));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio Troca Chave')",
                firmId.toString(), created);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), firmId.toString(), created);
        key(KEY_1);
    }

    @AfterEach
    void cleanUp() {
        if (firmId == null) {
            return;
        }
        String firm = firmId.toString();
        for (String stream : jdbc.queryForList("SELECT id FROM capture_stream WHERE scope_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM capture_read_failures WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_stream_alerts WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_stream_daily_stats WHERE stream_id = ?", stream);
        }
        jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
        jdbc.update("DELETE FROM provider_rate_slots WHERE scope_key = ?", firm);
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM recovery_tasks WHERE accounting_firm_id = ?", firm);
        if (company != null) {
            deleteCompany(company.toString());
            company = null;
        }
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plans WHERE id = ?", plan);
        }
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        firmId = null;
    }

    /** A company of the firm (E1) with the SIEG in its plan - the NSU stores its documents. */
    private UUID company() {
        Timestamp created = Timestamp.valueOf(NOW.minusDays(60));
        String plan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano', ?)",
                plan, created, firmId.toString());
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", plan);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'SIEG_INTEGRATION')", plan);
        UUID id = UUID.randomUUID();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, created, E1);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, 'Empresa Ficticia Troca', 1, 'PE')", id.toString(), created, firmId.toString(), document);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(), created, id.toString(), plan);
        return id;
    }

    private void deleteCompany(String id) {
        jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", id);
        jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", id);
        for (int pass = 0; pass < 3; pass++) {
            for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                    + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                try {
                    jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", id);
                } catch (org.springframework.dao.DataAccessException ignored) {
                    // a child table first - the next pass
                }
            }
        }
        String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, id);
        jdbc.update("DELETE FROM companies WHERE id = ?", id);
        jdbc.update("DELETE FROM documents WHERE id = ?", document);
    }

    private int documents() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, company.toString());
    }

    private int sources() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_sources WHERE company_id = ?", Integer.class,
                company.toString());
    }

    @Test
    void theDocumentsAlreadyStoredStayAndNothingIsDuplicatedWhenTheKeyChanges() {
        company = company();
        modeService.configure(firmId, RetrievalMode.NSU, NOW.toLocalDate().plusDays(30), "it");
        for (int nsu = 1; nsu <= 10; nsu++) {
            sieg.documents.put((long) nsu, NsuXmls.nfe(E1, OUTSIDER, "2026-11-20T10:00:00-03:00", nsu));
        }
        sieg.first = 1;
        sieg.last = 10;
        String id = stream().id();
        jdbc.update("UPDATE capture_stream SET cursor_value = 0, credential_fingerprint = ? WHERE id = ?", vault.fingerprint(KEY_1), id);
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        int stored = documents();
        int origins = sources();
        assertThat(stored).isEqualTo(10);

        // the new account delivers the same notes again (another NSU order would change nothing either)
        key(KEY_2);
        clock.set(NOW.plusMinutes(5));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(stream().credentialChangedAt()).isNotNull();
        assertThat(documents()).as("nothing lost, nothing doubled").isEqualTo(stored);
        assertThat(sources()).isEqualTo(origins);
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT access_key) FROM fiscal_documents WHERE company_id = ?", Integer.class,
                company.toString())).isEqualTo(stored);
    }

    /** The firm's SIEG key as the screen stores it (sealed only when the encryption is on; fingerprinted here). */
    private void key(String plain) {
        int updated = jdbc.update("UPDATE firm_integrations SET api_key = ?, api_key_fingerprint = ? WHERE accounting_firm_id = ?"
                + " AND type = 'SIEG'", vault.seal(plain), vault.fingerprint(plain), firmId.toString());
        if (updated == 0) {
            jdbc.update("INSERT INTO firm_integrations (id, accounting_firm_id, type, api_key, api_key_fingerprint, deleted,"
                            + " created_date, created_by) VALUES (?, ?, 'SIEG', ?, ?, 0, NOW(), 'it')", UUID.randomUUID().toString(),
                    firmId.toString(), vault.seal(plain), vault.fingerprint(plain));
        }
    }

    private CaptureStreamRepository.Stream stream() {
        return streamRepository.ensureFirmStream(firmId, "SIEG", RetrievalMode.NSU.name(), Instant.now());
    }

    private void datedDocuments(int count) {
        for (int nsu = 1; nsu <= count; nsu++) {
            sieg.documents.put((long) nsu, NsuXmls.nfe(E1, OUTSIDER, "2026-11-20T10:00:00-03:00", nsu));
        }
        sieg.first = 1;
        sieg.last = count;
    }

    @Test
    void anOldStreamWithoutAFingerprintOnlyRecordsIt() {
        modeService.configureNsuWithoutParallel(firmId, "it");
        String id = stream().id();
        jdbc.update("UPDATE capture_stream SET cursor_value = 20, provider_first_cursor = 1, provider_last_cursor = 20,"
                + " provider_range_checked_at = ?, first_load_done_at = ? WHERE id = ?", Timestamp.valueOf(NOW.plusHours(3)),
                Timestamp.valueOf(NOW.plusHours(2)), id);
        datedDocuments(20);

        NsuCaptureService.CycleResult result = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(result.status()).isEqualTo(NsuCaptureService.Status.DONE);
        CaptureStreamRepository.Stream after = stream();
        assertThat(after.cursor()).isEqualTo(20);
        assertThat(after.credentialFingerprint()).isEqualTo(vault.fingerprint(KEY_1));
        assertThat(after.credentialChangedAt()).isNull();
        assertThat(modeService.modeOf(modeService.row(firmId).orElseThrow())).isEqualTo(NsuModeService.Mode.NSU);
    }

    @Test
    void aChangedKeyResetsTheStreamExpiresTheOldFailuresAndGoesBackToTheParallel() {
        modeService.configureNsuWithoutParallel(firmId, "it");
        String id = stream().id();
        jdbc.update("UPDATE capture_stream SET cursor_value = 1200000, provider_first_cursor = 560000, provider_last_cursor = 1200000,"
                        + " provider_range_checked_at = ?, first_load_done_at = ?, last_up_to_date_at = ?, credential_fingerprint = ?"
                        + " WHERE id = ?", Timestamp.valueOf(NOW.plusHours(3)), Timestamp.valueOf(NOW.plusHours(2)),
                Timestamp.valueOf(NOW.plusHours(3)), vault.fingerprint(KEY_1), id);
        jdbc.update("INSERT INTO capture_read_failures (id, stream_id, lot_from, lot_to, reason, status, attempts, reader_version,"
                + " detected_at, created_by, created_date) VALUES (?, ?, 1000001, 1000050, 'NOT_XML', 'PENDING', 0, 1, NOW(), 'it', NOW())",
                UUID.randomUUID().toString(), id);
        key(KEY_2); // the ADMIN pasted the key of another account
        datedDocuments(30);

        NsuCaptureService.CycleResult result = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        CaptureStreamRepository.Stream after = stream();
        assertThat(after.credentialFingerprint()).isEqualTo(vault.fingerprint(KEY_2));
        assertThat(after.credentialChangedAt()).isNotNull();
        assertThat(after.cursor()).as("started over in the new account, never 1.200.000").isEqualTo(30);
        assertThat(after.providerFirst()).isEqualTo(1);
        assertThat(after.providerLast()).isEqualTo(30);
        assertThat(sieg.singleCalls.get()).as("the search ran again").isPositive();
        assertThat(result.status()).isEqualTo(NsuCaptureService.Status.DONE);
        assertThat(jdbc.queryForObject("SELECT status FROM capture_read_failures WHERE stream_id = ?", String.class, id))
                .isEqualTo("EXPIRED");
        var row = modeService.row(firmId).orElseThrow();
        assertThat(modeService.modeOf(row)).isEqualTo(NsuModeService.Mode.PARALLEL);
        assertThat(row.parallelUntil()).isEqualTo(LocalDate.of(2026, 12, 27));
        NsuHealthService.FirmHealth health = healthService.evaluateFirms(List.of(firmId)).get(firmId);
        assertThat(health.health().reasons()).contains(NsuHealthReason.CREDENTIAL_CHANGED);

        // the next cycle with the same key changes nothing
        clock.set(NOW.plusMinutes(5));
        captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);
        assertThat(stream().credentialChangedAt()).isEqualTo(after.credentialChangedAt());
        assertThat(stream().cursor()).isEqualTo(30);
        // still in ATTENTION for the day after the change, then not any more
        clock.set(NOW.plusHours(25));
        assertThat(healthService.evaluateFirms(List.of(firmId)).get(firmId).health().reasons())
                .doesNotContain(NsuHealthReason.CREDENTIAL_CHANGED);
    }

    @Test
    void aRefusedKeyInTheCycleIsMarkedInvalid() {
        modeService.configure(firmId, RetrievalMode.NSU, NOW.toLocalDate().plusDays(30), "it");
        jdbc.update("UPDATE firm_integrations SET api_key_validation = 'VALID' WHERE accounting_firm_id = ?", firmId.toString());
        sieg.failing = CaptureStreamCode.PROVIDER_AUTH_FAILED;

        NsuCaptureService.CycleResult result = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED);

        assertThat(result.failure()).isEqualTo(CaptureStreamCode.PROVIDER_AUTH_FAILED);
        Map<String, Object> row = jdbc.queryForMap("SELECT api_key_validation AS v, api_key_validated_at AS at FROM firm_integrations"
                + " WHERE accounting_firm_id = ?", firmId.toString());
        assertThat(row.get("v")).isEqualTo("INVALID");
        assertThat(row.get("at")).isNotNull();
    }
}
