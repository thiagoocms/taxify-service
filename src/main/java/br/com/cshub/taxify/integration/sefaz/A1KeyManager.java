package br.com.cshub.taxify.integration.sefaz;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;
import java.net.Socket;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Arrays;

/**
 * Key manager with a single alias: the company's A1. The JDK default (SunX509/PKIX) only offers a
 * certificate whose chain reaches one of the issuers listed by the server in the CertificateRequest -
 * when the .pfx lacks the ICP-Brasil intermediates (or they are not on that list) it sends an EMPTY
 * Certificate and the server ends the handshake ("handshake_failure"). Here the issuer list is ignored:
 * the A1 is always presented, only the key type must match (the JDK checks it again anyway).
 *
 * <p>Extends {@link X509ExtendedKeyManager} on purpose: {@code java.net.http.HttpClient} uses an
 * {@link SSLEngine}, and the default {@code chooseEngineClientAlias} of a plain key manager returns null.
 */
final class A1KeyManager extends X509ExtendedKeyManager {

    private final String alias;
    private final PrivateKey privateKey;
    private final X509Certificate[] chain;

    A1KeyManager(String alias, PrivateKey privateKey, X509Certificate[] chain) {
        if (chain == null || chain.length == 0) {
            throw new IllegalArgumentException("The certificate chain is empty");
        }
        this.alias = alias;
        this.privateKey = privateKey;
        this.chain = chain.clone();
    }

    @Override
    public String chooseClientAlias(String[] keyTypes, Principal[] issuers, Socket socket) {
        return matches(keyTypes) ? alias : null;
    }

    @Override
    public String chooseEngineClientAlias(String[] keyTypes, Principal[] issuers, SSLEngine engine) {
        return matches(keyTypes) ? alias : null;
    }

    @Override
    public String[] getClientAliases(String keyType, Principal[] issuers) {
        return matches(new String[] {keyType}) ? new String[] {alias} : null;
    }

    @Override
    public X509Certificate[] getCertificateChain(String requested) {
        return alias.equals(requested) ? chain.clone() : null;
    }

    @Override
    public PrivateKey getPrivateKey(String requested) {
        return alias.equals(requested) ? privateKey : null;
    }

    /** Client side only - never a server. */
    @Override
    public String[] getServerAliases(String keyType, Principal[] issuers) {
        return null;
    }

    @Override
    public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
        return null;
    }

    @Override
    public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
        return null;
    }

    /** Null or empty key types = no restriction; otherwise the key's algorithm ("RSA", "EC") must be listed. */
    private boolean matches(String[] keyTypes) {
        if (keyTypes == null || keyTypes.length == 0) {
            return true;
        }
        String algorithm = privateKey.getAlgorithm();
        return Arrays.stream(keyTypes).anyMatch(algorithm::equalsIgnoreCase);
    }
}
