package br.com.cshub.taxify.integration.sefaz;

import br.com.cshub.taxify.support.TestPfxFactory;
import org.junit.jupiter.api.Test;

import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** B-CI-02: what the bulk import needs of {@link A1Certificate} (CI-RN-07 rows 3 and 4, SHA-256, holder, instants). */
class A1CertificateImportSupportTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2027-11-15T13:00:00Z");

    @Test
    void wrongPasswordIsToldApartFromAFileThatIsNotACertificate() {
        byte[] pfx = TestPfxFactory.eCnpj("EMPRESA FICTICIA ALFA LTDA", "11222333000181", FROM, UNTIL, "teste123");

        Throwable wrongPassword = catchThrowable(() -> A1Certificate.open(pfx, "errada"));
        byte[] garbage = new byte[2048];
        new Random(7).nextBytes(garbage);
        Throwable notPfx = catchThrowable(() -> A1Certificate.open(garbage, "teste123"));

        assertThat(wrongPassword).isInstanceOf(GeneralSecurityException.class);
        assertThat(A1Certificate.isWrongPassword(wrongPassword)).isTrue();
        assertThat(notPfx).isInstanceOf(GeneralSecurityException.class);
        assertThat(A1Certificate.isWrongPassword(notPfx)).isFalse();
    }

    @Test
    void anEmptyPasswordOnAProtectedFileIsAWrongPassword() {
        byte[] pfx = TestPfxFactory.eCnpj("EMPRESA FICTICIA ALFA LTDA", "11222333000181", FROM, UNTIL, "teste123");

        assertThat(A1Certificate.isWrongPassword(catchThrowable(() -> A1Certificate.open(pfx, "")))).isTrue();
    }

    @Test
    void readsHolderCnpjFingerprintAndInstants() throws Exception {
        byte[] pfx = TestPfxFactory.eCnpj("EMPRESA FICTICIA ALFA LTDA", "11222333000181", FROM, UNTIL, "teste123");

        A1Certificate certificate = A1Certificate.open(pfx, "teste123");

        assertThat(certificate.cnpj()).isEqualTo("11222333000181");
        assertThat(certificate.holderName()).isEqualTo("EMPRESA FICTICIA ALFA LTDA");
        assertThat(certificate.fingerprintSha256()).matches("[0-9a-f]{64}");
        assertThat(certificate.notAfter()).isEqualTo(UNTIL);
        assertThat(certificate.notBefore()).isEqualTo(FROM);
    }

    @Test
    void theFingerprintIsOfTheCertificateNotOfTheFile() throws Exception {
        Instant until = Instant.parse("2027-03-10T12:00:00Z");
        byte[] first = TestPfxFactory.eCnpj("EMPRESA FICTICIA ALFA LTDA", "11222333000181", FROM, until, "teste123");
        byte[] second = TestPfxFactory.eCnpj("EMPRESA FICTICIA ALFA LTDA", "11222333000181", FROM, until, "teste123");

        assertThat(A1Certificate.open(first, "teste123").fingerprintSha256())
                .isNotEqualTo(A1Certificate.open(second, "teste123").fingerprintSha256());
        assertThat(A1Certificate.open(first, "teste123").fingerprintSha256())
                .isEqualTo(A1Certificate.open(first, "teste123").fingerprintSha256());
    }

    @Test
    void holderNameIsCutAt150Characters() throws Exception {
        byte[] pfx = TestPfxFactory.eCnpj("A".repeat(200), "11222333000181", FROM, UNTIL, "teste123");

        assertThat(A1Certificate.open(pfx, "teste123").holderName()).hasSize(150);
    }

    @Test
    void anECpfHasNoCnpj() throws Exception {
        byte[] pfx = TestPfxFactory.eCpf("FULANO EXEMPLO", "12345678909", FROM, UNTIL, "teste123");

        A1Certificate certificate = A1Certificate.open(pfx, "teste123");

        assertThat(certificate.cnpj()).isNull();
        assertThat(certificate.cpf()).isEqualTo("12345678909");
    }
}
