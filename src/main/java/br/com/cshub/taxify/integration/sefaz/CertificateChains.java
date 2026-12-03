package br.com.cshub.taxify.integration.sefaz;

import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Completes the chain an A1 presents in the TLS handshake: while the last certificate is not
 * self-signed, appends its issuer (same DN and a valid signature) found among the known authorities -
 * the other certificates inside the .pfx plus the optional ICP-Brasil bundle on the classpath
 * ({@value #BUNDLE}, PEM, public AC certificates). Without the issuer at hand the chain stays as it is.
 */
final class CertificateChains {

    /** Optional bundle with the ICP-Brasil intermediates/roots - absent today, so only the .pfx content is used. */
    static final String BUNDLE = "/certificates/icp-brasil-chain.pem";
    private static final int MAX_LENGTH = 10;

    private CertificateChains() {
    }

    static X509Certificate[] complete(X509Certificate[] chain, Collection<X509Certificate> authorities) {
        List<X509Certificate> result = new ArrayList<>(List.of(chain));
        while (result.size() < MAX_LENGTH) {
            X509Certificate last = result.getLast();
            if (isSelfSigned(last)) {
                break;
            }
            X509Certificate issuer = issuerOf(last, authorities);
            if (issuer == null || result.contains(issuer)) {
                break;
            }
            result.add(issuer);
        }
        return result.toArray(X509Certificate[]::new);
    }

    static boolean isSelfSigned(X509Certificate certificate) {
        return certificate.getSubjectX500Principal().equals(certificate.getIssuerX500Principal())
                && signedBy(certificate, certificate);
    }

    /** The ICP-Brasil bundle, read once - empty when it isn't packaged or can't be read. */
    static List<X509Certificate> bundledAuthorities() {
        return Bundle.AUTHORITIES;
    }

    private static X509Certificate issuerOf(X509Certificate certificate, Collection<X509Certificate> authorities) {
        for (X509Certificate candidate : authorities) {
            if (candidate.getSubjectX500Principal().equals(certificate.getIssuerX500Principal())
                    && signedBy(certificate, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean signedBy(X509Certificate certificate, X509Certificate issuer) {
        try {
            certificate.verify(issuer.getPublicKey());
            return true;
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private static final class Bundle {
        private static final List<X509Certificate> AUTHORITIES = load();

        private static List<X509Certificate> load() {
            try (InputStream in = CertificateChains.class.getResourceAsStream(BUNDLE)) {
                if (in == null) {
                    return List.of();
                }
                List<X509Certificate> certificates = new ArrayList<>();
                for (Certificate certificate : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                    if (certificate instanceof X509Certificate x509) {
                        certificates.add(x509);
                    }
                }
                return List.copyOf(certificates);
            } catch (IOException | GeneralSecurityException e) {
                return List.of();
            }
        }
    }
}
