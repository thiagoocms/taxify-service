package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.integration.FirmIntegrationKeyBackfill;
import br.com.cshub.taxify.service.integration.IntegrationKeyVault;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.service.capture.nsu.FakeCursorProvider;
import br.com.cshub.taxify.service.capture.nsu.NsuPanelService;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The SIEG key of a firm through the screen's routes (spec NSU fase 2, N2-RN-13 to 16; CA-N2-12, 14, 16; CT-N2-12, 13,
 * 17), with the encryption on and a fictitious CERT_ENCRYPTION_KEY: stored as {@code enc:v1:} with a 64-hex
 * fingerprint, shown only as the mask, read back in text; the same key in another firm is 409; the backfill encrypts
 * each old key once even with two instances. Fictitious firms, keys and e-mails; only with DB_HOST=localhost.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.secrets.key=" + SiegCredentialIntegrationTest.SECRET,
        "taxify.integration-key.encryption-enabled=true",
        "taxify.integration-key.backfill-on-startup=false",
        "taxify.integration-key.validation-enabled=true"
})
class SiegCredentialIntegrationTest {

    /** The SIEG of the tests (never the real one): the validation asks it for the range. */
    @TestConfiguration
    static class FakeSieg {
        @Bean
        @Primary
        FakeCursorProvider credentialTestSieg() {
            return new FakeCursorProvider();
        }
    }

    /** 32 fictitious bytes in base64 - a test key, never a real one. */
    static final String SECRET = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    static final String BASE = "/api/v1";
    static final String PASSWORD = "SenhaDeTeste2026";
    static final String KEY_1 = "chave-ficticia-0001-abcdef";
    static final String KEY_2 = "chave-ficticia-0002-123456";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PasswordEncoder passwordEncoder;
    @Autowired
    FirmIntegrationService integrations;
    @Autowired
    FirmIntegrationKeyBackfill backfill;
    @Autowired
    IntegrationKeyVault vault;
    @Autowired
    FakeCursorProvider sieg;
    @Autowired
    NsuPanelService panel;

    final String prefix = "itkey" + Integer.toHexString((int) (Math.random() * 0xfffff)) + ".";
    final List<String> firms = new ArrayList<>();
    String firm1;
    String firm2;

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        sieg.reset();
        sieg.first = 1;
        sieg.last = 10;
        firm1 = firm("Escritorio Chave Um");
        firm2 = firm("Escritorio Chave Dois");
        user(firm1, "admin1", "ADMIN");
        user(firm2, "admin2", "ADMIN");
    }

    @AfterEach
    void tearDown() {
        for (String firm : firms) {
            jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM provider_rate_slots WHERE scope_key = ?", firm);
            jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE uap FROM user_access_profiles uap JOIN users u ON u.id = uap.user_id WHERE u.accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        }
    }

    String firm(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', ?)", id,
                Timestamp.valueOf(LocalDateTime.now()), name);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), id, Timestamp.valueOf(LocalDateTime.now()));
        firms.add(id);
        return id;
    }

    void user(String firm, String login, String profile) {
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CPF')",
                document, now, String.valueOf(10_000_000_000L + (long) (Math.random() * 89_999_999_999L)));
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'it', ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), now, profile, firm, document, prefix + login, "Pessoa Ficticia " + login,
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
    }

    String token(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((prefix + login + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        MvcResult result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(BASE + "/auth")
                .contentType(MediaType.APPLICATION_JSON).content("{\"auth\":\"" + auth + "\"}")).andReturn();
        assertThat(result.getResponse().getStatus()).as("login " + login).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    MvcResult call(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + token)).andReturn();
    }

    MvcResult saveKey(String token, String key) throws Exception {
        return call(put(BASE + "/integrations/SIEG/api-key").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("apiKey", key))), token);
    }

    JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    Map<String, Object> stored(String firm) {
        return jdbc.queryForMap("SELECT api_key, api_key_fingerprint FROM firm_integrations WHERE accounting_firm_id = ?"
                + " AND type = 'SIEG'", firm);
    }

    @Test
    void theKeyIsStoredEncryptedShownMaskedAndReadBackInText() throws Exception {
        String token = token("admin1");

        MvcResult saved = saveKey(token, "  " + KEY_1 + " ");

        assertThat(saved.getResponse().getStatus()).as(saved.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(body(saved).get("apiKeyHint").asText()).isEqualTo("••••cdef");
        assertThat(saved.getResponse().getContentAsString()).doesNotContain(KEY_1).doesNotContain("enc:v1:");
        Map<String, Object> row = stored(firm1);
        assertThat((String) row.get("api_key")).startsWith("enc:v1:").doesNotContain("abcdef");
        assertThat((String) row.get("api_key_fingerprint")).matches("[0-9a-f]{64}");
        assertThat(integrations.getApiKey(UUID.fromString(firm1), IntegrationType.SIEG)).isEqualTo(KEY_1);

        JsonNode list = body(call(get(BASE + "/integrations"), token));
        JsonNode sieg = null;
        for (JsonNode item : list) {
            if ("SIEG".equals(item.get("type").asText())) {
                sieg = item;
            }
        }
        assertThat(sieg).isNotNull();
        assertThat(sieg.get("configured").asBoolean()).isTrue();
        assertThat(sieg.get("apiKeyHint").asText()).isEqualTo("••••cdef");
        assertThat(sieg.has("validation")).isTrue();
    }

    @Test
    void theSameKeyInAnotherFirmIsRefusedAndNothingChangesThere() throws Exception {
        assertThat(saveKey(token("admin1"), KEY_1).getResponse().getStatus()).isEqualTo(200);
        String token2 = token("admin2");
        assertThat(saveKey(token2, KEY_2).getResponse().getStatus()).isEqualTo(200);
        Map<String, Object> before = stored(firm2);

        MvcResult refused = saveKey(token2, KEY_1);

        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(refused).get("code").asText()).isEqualTo("error.integration.api.key.in.use");
        assertThat(refused.getResponse().getContentAsString()).doesNotContain(KEY_1);
        assertThat(stored(firm2)).isEqualTo(before);
        // the firm's own key saved again is no conflict
        assertThat(saveKey(token2, KEY_2).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void anOldKeyInTextAlsoBlocksTheSameKeyElsewhere() throws Exception {
        plainRow(firm1, KEY_1); // stored before the encryption, without a fingerprint

        MvcResult refused = saveKey(token("admin2"), KEY_1);

        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void theBackfillEncryptsEachOldKeyOnceEvenWithTwoInstances() throws Exception {
        Map<String, String> others = otherRows();
        try {
            String a = plainRow(firm1, KEY_1);
            String b = plainRow(firm2, KEY_2);
            String c = firm("Escritorio Chave Tres");
            String cRow = plainRow(c, "chave-ficticia-0003-777777");
            String d = firm("Escritorio Chave Quatro");
            String dRow = plainRow(d, "placeholder");
            String sealed = vault.seal("chave-ficticia-0004-888888");
            jdbc.update("UPDATE firm_integrations SET api_key = ? WHERE id = ?", sealed, dRow);
            int plainBefore = jdbc.queryForObject("SELECT COUNT(*) FROM firm_integrations WHERE api_key IS NOT NULL"
                    + " AND api_key <> '' AND api_key NOT LIKE 'enc:v1:%'", Integer.class);

            ExecutorService pool = Executors.newFixedThreadPool(2);
            Future<FirmIntegrationKeyBackfill.Result> first = pool.submit(backfill::run);
            Future<FirmIntegrationKeyBackfill.Result> second = pool.submit(backfill::run);
            int encrypted = first.get().encrypted() + second.get().encrypted();
            pool.shutdown();

            // each key encrypted once across both (other tests' leftovers may be skipped as repeated keys)
            assertThat(encrypted).isBetween(3, plainBefore);
            for (String[] row : new String[][]{{a, KEY_1}, {b, KEY_2}, {cRow, "chave-ficticia-0003-777777"}}) {
                String value = jdbc.queryForObject("SELECT api_key FROM firm_integrations WHERE id = ?", String.class, row[0]);
                assertThat(value).startsWith("enc:v1:");
                assertThat(vault.open(value)).isEqualTo(row[1]);
                assertThat(jdbc.queryForObject("SELECT api_key_fingerprint FROM firm_integrations WHERE id = ?", String.class, row[0]))
                        .isEqualTo(vault.fingerprint(row[1]));
            }
            assertThat(jdbc.queryForObject("SELECT api_key FROM firm_integrations WHERE id = ?", String.class, dRow))
                    .as("already encrypted: left as it was").isEqualTo(sealed);
            FirmIntegrationKeyBackfill.Result again = backfill.run();
            assertThat(again.encrypted()).isZero();
            assertThat(again.alreadyEncrypted()).isGreaterThanOrEqualTo(4);
            assertThat(integrations.getApiKey(UUID.fromString(firm1), IntegrationType.SIEG)).isEqualTo(KEY_1);
        } finally {
            others.forEach((id, value) -> jdbc.update("UPDATE firm_integrations SET api_key = ?, api_key_fingerprint = NULL"
                    + " WHERE id = ?", value, id));
        }
    }

    @Test
    void aKeyWrittenByAnOlderImageGetsItsFingerprintAgainAndTheWayBackDecryptsEverything() throws Exception {
        Map<String, String> others = otherRows();
        try {
            assertThat(saveKey(token("admin1"), KEY_1).getResponse().getStatus()).isEqualTo(200);
            // an older image pasted another key in text, leaving the old fingerprint behind
            jdbc.update("UPDATE firm_integrations SET api_key = ? WHERE accounting_firm_id = ?", KEY_2, firm1);

            backfill.run();

            String stored = (String) stored(firm1).get("api_key");
            assertThat(stored).startsWith("enc:v1:");
            assertThat(vault.open(stored)).isEqualTo(KEY_2);
            assertThat(stored(firm1).get("api_key_fingerprint")).isEqualTo(vault.fingerprint(KEY_2));

            int decrypted = backfill.decryptAll();

            assertThat(decrypted).isPositive();
            assertThat(stored(firm1).get("api_key")).isEqualTo(KEY_2);
            assertThat(stored(firm1).get("api_key_fingerprint")).isEqualTo(vault.fingerprint(KEY_2));
            assertThat(backfill.decryptAll()).as("nothing left to decrypt").isZero();
        } finally {
            others.forEach((id, value) -> jdbc.update("UPDATE firm_integrations SET api_key = ?, api_key_fingerprint = NULL"
                    + " WHERE id = ?", value, id));
        }
    }

    /** The other tests' rows, given back as they were (the backfill goes over the whole table). */
    Map<String, String> otherRows() {
        Map<String, String> rows = new java.util.HashMap<>();
        jdbc.query("SELECT id, api_key FROM firm_integrations WHERE api_key IS NOT NULL", rs -> {
            rows.put(rs.getString(1), rs.getString(2));
        });
        return rows;
    }

    String plainRow(String firm, String key) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO firm_integrations (id, accounting_firm_id, type, api_key, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'SIEG', ?, 0, ?, 'it')", id, firm, key, Timestamp.valueOf(LocalDateTime.now()));
        return id;
    }

    // ------------------------------------------------------------------ B-N2-07: validation and the NSU switch

    Map<String, Object> validation(String firm) {
        return jdbc.queryForMap("SELECT api_key_validation AS v, api_key_validated_at AS at, provider_documents AS docs"
                + " FROM firm_integrations WHERE accounting_firm_id = ? AND type = 'SIEG'", firm);
    }

    @Test
    void aKeyTheSiegAcceptsIsValidWithTheSizeOfTheAccount() throws Exception {
        sieg.first = 563_888;
        sieg.last = 1_214_885;

        MvcResult saved = saveKey(token("admin1"), KEY_1);

        assertThat(saved.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = body(saved);
        assertThat(body.get("validation").asText()).isEqualTo("VALID");
        assertThat(body.get("providerDocuments").asLong()).isEqualTo(650_998L);
        assertThat(body.get("validatedAt").isNull()).isFalse();
        assertThat(validation(firm1).get("v")).isEqualTo("VALID");
        assertThat(sieg.rangeCalls.get()).isEqualTo(1);
    }

    @Test
    void aKeyTheSiegRefusesIs422AndTheOldKeyAndItsValidationStay() throws Exception {
        String token = token("admin1");
        assertThat(saveKey(token, KEY_1).getResponse().getStatus()).isEqualTo(200);
        Map<String, Object> before = stored(firm1);
        Map<String, Object> validated = validation(firm1);
        sieg.failing = CaptureStreamCode.PROVIDER_AUTH_FAILED;

        MvcResult refused = saveKey(token, KEY_2);

        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(refused).get("code").asText()).isEqualTo("error.integration.sieg.key.invalid");
        assertThat(refused.getResponse().getContentAsString()).doesNotContain(KEY_2);
        assertThat(stored(firm1)).isEqualTo(before);
        assertThat(validation(firm1)).isEqualTo(validated);
        assertThat(integrations.getApiKey(UUID.fromString(firm1), IntegrationType.SIEG)).isEqualTo(KEY_1);
    }

    @Test
    void theSiegOutOfReachStoresTheKeyAsUnverified() throws Exception {
        sieg.failing = CaptureStreamCode.PROVIDER_UNAVAILABLE; // 5xx or the 10 s timeout

        MvcResult saved = saveKey(token("admin1"), KEY_1);

        assertThat(saved.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(saved).get("validation").asText()).isEqualTo("UNVERIFIED");
        assertThat(integrations.getApiKey(UUID.fromString(firm1), IntegrationType.SIEG)).isEqualTo(KEY_1);
        assertThat(validation(firm1).get("docs")).isNull();
    }

    @Test
    void aRepeatedKeyNeverReachesTheSieg() throws Exception {
        assertThat(saveKey(token("admin1"), KEY_1).getResponse().getStatus()).isEqualTo(200);
        int calls = sieg.rangeCalls.get();

        assertThat(saveKey(token("admin2"), KEY_1).getResponse().getStatus()).isEqualTo(409);
        assertThat(sieg.rangeCalls.get()).isEqualTo(calls);
    }

    @Test
    void removingTheKeyClearsItWithoutAskingTheSieg() throws Exception {
        String token = token("admin1");
        assertThat(saveKey(token, KEY_1).getResponse().getStatus()).isEqualTo(200);
        int calls = sieg.rangeCalls.get();

        MvcResult removed = saveKey(token, "");

        assertThat(removed.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(removed).get("configured").asBoolean()).isFalse();
        assertThat(validation(firm1).get("v")).isNull();
        assertThat(sieg.rangeCalls.get()).isEqualTo(calls);
    }

    @Test
    void theNsuGoesOnOnlyWithAUsableKey() throws Exception {
        UUID f3 = UUID.fromString(firm1);
        assertThatThrownBy(() -> panel.configure(f3, new NsuDTOs.CaptureProviderRequest(null, "NSU", null, null), "it"))
                .isInstanceOfSatisfying(ConflictException.class,
                        error -> assertThat(error.getCode()).isEqualTo("error.capture.nsu.credential.missing"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_capture_providers WHERE accounting_firm_id = ?", Integer.class,
                firm1)).isZero();

        assertThat(saveKey(token("admin1"), KEY_1).getResponse().getStatus()).isEqualTo(200);
        jdbc.update("UPDATE firm_integrations SET api_key_validation = 'INVALID' WHERE accounting_firm_id = ?", firm1);
        assertThatThrownBy(() -> panel.configure(f3, new NsuDTOs.CaptureProviderRequest(null, "NSU", null, null), "it"))
                .isInstanceOfSatisfying(ConflictException.class,
                        error -> assertThat(error.getCode()).isEqualTo("error.capture.nsu.credential.invalid"));

        jdbc.update("UPDATE firm_integrations SET api_key_validation = 'UNVERIFIED' WHERE accounting_firm_id = ?", firm1);
        NsuDTOs.CaptureProvider on = panel.configure(f3, new NsuDTOs.CaptureProviderRequest(null, "NSU", null, null), "it");
        assertThat(on.enabled()).isTrue();
        assertThat(on.credentialWarning()).isEqualTo("UNVERIFIED");
        assertThat(on.credential().validation()).isEqualTo("UNVERIFIED");
        assertThat(json.writeValueAsString(on)).doesNotContain(KEY_1).doesNotContain("cdef");

        jdbc.update("UPDATE firm_integrations SET api_key_validation = 'VALID' WHERE accounting_firm_id = ?", firm1);
        assertThat(panel.configure(f3, new NsuDTOs.CaptureProviderRequest(null, "NSU", null, null), "it").credentialWarning()).isNull();
        // turning it off never asks for a key
        jdbc.update("UPDATE firm_integrations SET api_key = NULL WHERE accounting_firm_id = ?", firm1);
        assertThat(panel.configure(f3, new NsuDTOs.CaptureProviderRequest(null, "PERIOD", null, null), "it").enabled()).isFalse();
    }

    @Test
    void theConsoleShowsTheCredentialAndThePreconditions() throws Exception {
        NsuDTOs.CaptureProvider none = panel.providerOf(UUID.fromString(firm1));
        assertThat(none.credential()).isNull();
        assertThat(none.credentialWarning()).isNull();
        assertThat(none.preconditions()).extracting(NsuDTOs.Precondition::code)
                .containsExactly("CREDENTIAL_OK", "NOT_BLOCKED", "TERMS_ACCEPTED", "HAS_SIEG_COMPANIES", "ENCRYPTION_KEY_PRESENT");
        assertThat(none.preconditions()).extracting(NsuDTOs.Precondition::ok).containsExactly(false, true, true, false, true);

        sieg.first = 1;
        sieg.last = 400;
        assertThat(saveKey(token("admin1"), KEY_1).getResponse().getStatus()).isEqualTo(200);
        NsuDTOs.CaptureProvider withKey = panel.providerOf(UUID.fromString(firm1));
        assertThat(withKey.credential().configured()).isTrue();
        assertThat(withKey.credential().validation()).isEqualTo("VALID");
        assertThat(withKey.credential().providerDocuments()).isEqualTo(400L);
        assertThat(withKey.preconditions().getFirst().ok()).isTrue();
        JsonNode body = json.valueToTree(withKey);
        assertThat(body.get("credential").has("apiKeyHint")).isFalse();
        assertThat(body.toString()).doesNotContain(KEY_1).doesNotContain("cdef");
    }
}
