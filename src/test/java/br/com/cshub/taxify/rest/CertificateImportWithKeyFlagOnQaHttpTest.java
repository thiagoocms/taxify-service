package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** QA by real HTTP of the temporary flag allow-without-encryption-key: with the key it always encrypts, even with the flag on. */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.certificate-import.enabled=true",
        "taxify.secrets.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "taxify.certificate.import.allow-without-encryption-key=true"})
class CertificateImportWithKeyFlagOnQaHttpTest extends CertificateImportKeyModesQaSupport {

    @Test
    void importIsEncrypted() throws Exception {
        assertThat(settings().get("encryptionConfigured").asBoolean()).isTrue();
        assertThat(settings().get("allowWithoutEncryptionKey").asBoolean()).isTrue();
        assertThat(flow()).containsExactly(200, 201, 200);
        Map<String, Object> row = jdbc.queryForMap("SELECT file_path, password_encrypted FROM company_certificates WHERE company_id = ?", company);
        assertThat((String) row.get("file_path")).endsWith(".pfx.enc");
        assertThat((String) row.get("password_encrypted")).startsWith("enc:");
        assertLogsClean(false);
    }
}
