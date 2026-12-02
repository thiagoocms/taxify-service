package br.com.cshub.taxify.support;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fictitious A1 certificates (.pfx) generated in memory for the tests of the bulk import (B-CI-06): self-signed, with the
 * ICP-Brasil subject CN ({@code RAZAO:CNPJ}), the validity and the password the test picks. Nothing is read from or written
 * to disk and no real certificate exists in the repository. One RSA key is generated once and shared (the certificates
 * differ by serial, validity and subject, so their SHA-256 differ).
 */
public final class TestPfxFactory {

    private static final AtomicLong SERIAL = new AtomicLong(1000);
    private static KeyPair keyPair;

    private TestPfxFactory() {
    }

    /** An e-CNPJ: CN {@code "<name>:<cnpj>"}. */
    public static byte[] eCnpj(String name, String cnpj, Instant notBefore, Instant notAfter, String password) {
        return pfx(name + ":" + cnpj, notBefore, notAfter, password);
    }

    /** An e-CPF: CN {@code "<name>:<cpf>"} (11 digits). */
    public static byte[] eCpf(String name, String cpf, Instant notBefore, Instant notAfter, String password) {
        return pfx(name + ":" + cpf, notBefore, notAfter, password);
    }

    public static byte[] pfx(String commonName, Instant notBefore, Instant notAfter, String password) {
        try {
            KeyPair pair = keyPair();
            X500Name subject = new X500Name("CN=" + commonName + ",OU=Teste,O=ICP-Brasil,C=BR");
            X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(subject,
                    BigInteger.valueOf(SERIAL.incrementAndGet()), Date.from(notBefore), Date.from(notAfter), subject,
                    pair.getPublic());
            X509Certificate certificate = new JcaX509CertificateConverter()
                    .getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate())));
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null, null);
            char[] chars = password.toCharArray();
            store.setKeyEntry("a1", pair.getPrivate(), chars, new java.security.cert.Certificate[]{certificate});
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            store.store(out, chars);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Could not build the test certificate", e);
        }
    }

    private static synchronized KeyPair keyPair() throws Exception {
        if (keyPair == null) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keyPair = generator.generateKeyPair();
        }
        return keyPair;
    }
}
