package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import br.com.cshub.taxify.support.TestPfxFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Temporary flag allow-without-encryption-key (decision of 02/12): no key + flag on stores like the single upload does. */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.certificate-import.enabled=true", "taxify.secrets.key=",
        "taxify.certificate.import.allow-without-encryption-key=true"})
class CertificateImportWithoutKeyIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0);
    private static final String CNPJ = ReformItSupport.cnpj("11222333", "0001");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private ReformItSupport it;
    private String admin;
    private String company;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itnk");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Sem Chave", "ACTIVE");
        it.user(firm, "adminNk", "ADMIN", null);
        company = it.company(firm, "Alfa Ltda", CNPJ, "SIMPLES_NACIONAL");
        admin = it.token("adminNk");
    }

    @AfterEach
    void tearDown() {
        for (String f : it.firms) {
            jdbc.update("DELETE cc FROM company_certificates cc JOIN companies c ON c.id = cc.company_id WHERE c.accounting_firm_id = ?", f);
            jdbc.update("DELETE FROM certificate_import_batches WHERE accounting_firm_id = ?", f);
        }
        it.removeAll();
    }

    private MvcResult postJson(String path, Object body) throws Exception {
        return it.call(post(BASE + "/certificate-imports" + path).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)), admin);
    }

    private Map<String, Object> item() {
        Instant until = Instant.now().plus(300, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        byte[] pfx = TestPfxFactory.eCnpj("EMPRESA FICTICIA", CNPJ, Instant.now().minus(30, ChronoUnit.DAYS), until, "teste123");
        return Map.of("ref", 1, "contentBase64", Base64.getEncoder().encodeToString(pfx), "password", "teste123");
    }

    @Test
    void settingsTellTheFrontThereIsNoKeyButTheImportIsAllowed() throws Exception {
        JsonNode settings = it.ok(get(BASE + "/certificate-imports/settings"), admin);

        assertThat(settings.get("encryptionConfigured").asBoolean()).isFalse();
        assertThat(settings.get("allowWithoutEncryptionKey").asBoolean()).isTrue();
    }

    @Test
    void previewAndImportWorkAndTheRecordIsIdentifiableAsPlain() throws Exception {
        assertThat(status(postJson("/preview", Map.of("items", List.of(item()))))).isEqualTo(200);

        MvcResult started = postJson("", Map.of("expectedFiles", 1));
        assertThat(status(started)).isEqualTo(201);
        String batch = it.body(started).get("batchId").asText();
        assertThat(status(postJson("/" + batch + "/items", Map.of("items", List.of(item()))))).isEqualTo(200);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT file_path, password_encrypted, import_batch_id FROM company_certificates WHERE company_id = ?", company);
        assertThat((String) row.get("file_path")).endsWith(".pfx").doesNotEndWith(".pfx.enc");
        assertThat((String) row.get("password_encrypted")).startsWith("plain:");
        assertThat(row.get("import_batch_id")).hasToString(batch);
    }
}
