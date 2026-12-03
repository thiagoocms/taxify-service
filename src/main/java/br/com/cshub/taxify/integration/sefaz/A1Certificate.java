package br.com.cshub.taxify.integration.sefaz;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An A1 (.pfx / PKCS#12) opened in memory - no key ever written to disk. Gives the TLS
 * context for the SEFAZ mutual-TLS call and what's shown on screen (holder, CNPJ, validity).
 */
public final class A1Certificate {

    /** ICP-Brasil e-CNPJ subject CN: "RAZAO SOCIAL:12345678000199". */
    private static final Pattern CNPJ_IN_CN = Pattern.compile(":(\\d{14})\\b");
    /** ICP-Brasil e-CPF subject CN: "NOME DO TITULAR:12345678901". */
    private static final Pattern CPF_IN_CN = Pattern.compile(":(\\d{11})\\b");

    private final KeyStore keyStore;
    private final char[] password;
    private final String alias;
    private final X509Certificate certificate;
    private final X509Certificate[] chain;

    private A1Certificate(KeyStore keyStore, char[] password, String alias, X509Certificate certificate)
            throws GeneralSecurityException {
        this.keyStore = keyStore;
        this.password = password;
        this.alias = alias;
        this.certificate = certificate;
        this.chain = presentedChain(keyStore, alias, certificate);
    }

    /** @throws GeneralSecurityException wrong password, not a PKCS#12 or no private key inside */
    public static A1Certificate open(byte[] pfx, String password) throws GeneralSecurityException {
        char[] chars = password == null ? new char[0] : password.toCharArray();
        try {
            return open(pfx, chars);
        } catch (GeneralSecurityException | RuntimeException e) {
            Arrays.fill(chars, (char) 0); // best effort: no copy of the password is left behind by a failed opening
            throw e;
        }
    }

    private static A1Certificate open(byte[] pfx, char[] chars) throws GeneralSecurityException {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try {
            keyStore.load(new ByteArrayInputStream(pfx), chars);
        } catch (IOException e) {
            throw new GeneralSecurityException("Could not open the certificate", e); // no "password" here: isWrongPassword reads the cause chain
        }
        for (String alias : Collections.list(keyStore.aliases())) {
            if (keyStore.isKeyEntry(alias) && keyStore.getCertificate(alias) instanceof X509Certificate x509) {
                return new A1Certificate(keyStore, chars, alias, x509);
            }
        }
        throw new GeneralSecurityException("The .pfx has no private key");
    }

    /**
     * Mutual TLS with the A1 always presented ({@link A1KeyManager}: whatever issuers the server lists)
     * and its chain completed with the intermediates at hand ({@link CertificateChains}).
     */
    public SSLContext sslContext() throws GeneralSecurityException {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(new KeyManager[] {keyManager()}, null, null); // server trust: the JVM's default (SEFAZ AN chains to a public root)
        return context;
    }

    A1KeyManager keyManager() throws GeneralSecurityException {
        return new A1KeyManager(alias, privateKey(), chain);
    }

    /** The holder's private key - for signing events (XMLDSig); never leaves memory. */
    public PrivateKey privateKey() throws GeneralSecurityException {
        if (keyStore.getKey(alias, password) instanceof PrivateKey key) {
            return key;
        }
        throw new GeneralSecurityException("The .pfx has no private key");
    }

    /** How many certificates the TLS handshake presents (end certificate + intermediates found). */
    public int presentedChainLength() {
        return chain.length;
    }

    /**
     * For a failed handshake's log - no holder data: the chain length, the end certificate's issuer (an AC
     * name) and whether the chain reaches a self-signed root.
     */
    public String handshakeDiagnostics() {
        return "chain=" + chain.length + " issuer=\"" + certificate.getIssuerX500Principal().getName()
                + "\" rootIncluded=" + CertificateChains.isSelfSigned(chain[chain.length - 1]);
    }

    private static X509Certificate[] presentedChain(KeyStore keyStore, String alias, X509Certificate certificate)
            throws GeneralSecurityException {
        Certificate[] stored = keyStore.getCertificateChain(alias);
        List<X509Certificate> chain = new ArrayList<>();
        if (stored != null) {
            for (Certificate item : stored) {
                if (item instanceof X509Certificate x509) {
                    chain.add(x509);
                }
            }
        }
        if (chain.isEmpty() || !chain.getFirst().equals(certificate)) {
            chain.clear();
            chain.add(certificate);
        }
        List<X509Certificate> authorities = new ArrayList<>();
        for (String other : Collections.list(keyStore.aliases())) {
            if (keyStore.getCertificate(other) instanceof X509Certificate x509 && !x509.equals(certificate)) {
                authorities.add(x509);
            }
        }
        authorities.addAll(CertificateChains.bundledAuthorities());
        return CertificateChains.complete(chain.toArray(X509Certificate[]::new), authorities);
    }

    public X509Certificate x509() {
        return certificate;
    }

    public String subjectName() {
        return certificate.getSubjectX500Principal().getName();
    }

    /** The holder's CNPJ, from the CN - null for certificates that don't follow the e-CNPJ layout. */
    public String cnpj() {
        Matcher matcher = CNPJ_IN_CN.matcher(subjectName());
        return matcher.find() ? matcher.group(1) : null;
    }

    /** The holder's CPF, from the CN of an e-CPF ("NOME:12345678901") - null for an e-CNPJ or another layout. */
    public String cpf() {
        Matcher matcher = CPF_IN_CN.matcher(subjectName());
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * Whether {@link #open} failed because of the password - the JDK says it through an
     * {@link UnrecoverableKeyException} or a message about the password / the MAC of the PKCS#12 - and not because the
     * bytes are not a certificate (CI-RN-07, rows 3 and 4). Looks at every level of the cause chain; never reads
     * the message to show it.
     */
    public static boolean isWrongPassword(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof UnrecoverableKeyException) {
                return true;
            }
            String message = cause.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("password") || lower.contains("mac ")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** SHA-256 of the X.509 in DER (the certificate, not the .pfx), lowercase hexadecimal (64 characters). */
    public String fingerprintSha256() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not fingerprint the certificate", e);
        }
    }

    /** The holder's name: the part of the subject CN before the ':' ("RAZAO SOCIAL:CNPJ"), cut at 150 characters. */
    public String holderName() {
        String common = null;
        try {
            for (Rdn rdn : new LdapName(subjectName()).getRdns()) {
                if ("CN".equalsIgnoreCase(rdn.getType())) {
                    common = String.valueOf(rdn.getValue());
                    break;
                }
            }
        } catch (InvalidNameException e) {
            // falls through to the whole subject
        }
        String name = common == null ? subjectName() : common;
        int colon = name.indexOf(':');
        String holder = (colon < 0 ? name : name.substring(0, colon)).strip();
        return holder.length() <= 150 ? holder : holder.substring(0, 150);
    }

    /** The instant the certificate stops being valid ({@code notAfter}) - to compare, never a local date. */
    public Instant notAfter() {
        return certificate.getNotAfter().toInstant();
    }

    public Instant notBefore() {
        return certificate.getNotBefore().toInstant();
    }

    /** Best effort: clears the copy of the password this object holds (the .pfx bytes are the caller's). */
    public void wipe() {
        Arrays.fill(password, (char) 0);
    }

    public LocalDateTime validFrom() {
        return LocalDateTime.ofInstant(certificate.getNotBefore().toInstant(), ZoneId.systemDefault());
    }

    public LocalDateTime validUntil() {
        return LocalDateTime.ofInstant(certificate.getNotAfter().toInstant(), ZoneId.systemDefault());
    }
}
