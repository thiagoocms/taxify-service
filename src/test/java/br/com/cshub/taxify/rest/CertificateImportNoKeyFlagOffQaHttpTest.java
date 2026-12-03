package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** QA by real HTTP of the temporary flag allow-without-encryption-key: no key + flag false keeps the 409 and stores nothing. */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.certificate-import.enabled=true", "taxify.secrets.key=",
        "taxify.certificate.import.allow-without-encryption-key=false"})
class CertificateImportNoKeyFlagOffQaHttpTest extends CertificateImportKeyModesQaSupport {

    @Test
    void previewAndStartAreRefused() throws Exception {
        assertThat(settings().get("encryptionConfigured").asBoolean()).isFalse();
        assertThat(settings().get("allowWithoutEncryptionKey").asBoolean()).isFalse();
        assertThat(flow()).containsExactly(409, 409);
        assertThat(storedCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM certificate_import_batches WHERE accounting_firm_id = ?", Integer.class, firm)).isZero();
        assertLogsClean(false);
    }
}
