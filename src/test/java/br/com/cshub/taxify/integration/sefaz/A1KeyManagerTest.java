package br.com.cshub.taxify.integration.sefaz;

import org.junit.jupiter.api.Test;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.security.KeyStore;
import java.security.Principal;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The A1 is always offered in mutual TLS, whatever issuers the server asks for. Fixtures (fictitious, generated
 * with openssl): "AC RAIZ FICTICIA DE TESTE" -> "AC INTERMEDIARIA FICTICIA DE TESTE" -> "EMPRESA FICTICIA LTDA";
 * {@code a1-end-only.pfx} carries only the end certificate, {@code a1-full-chain.pfx} the three; password teste123.
 */
class A1KeyManagerTest {

    private static final String PASSWORD = "teste123";
    /** An issuer list that matches nothing of the A1's chain - like the ADN's list for a certificate it doesn't know. */
    private static final Principal[] OTHER_ISSUERS = {new X500Principal("CN=AC QUE NAO EMITIU ESTE CERTIFICADO,O=OUTRA")};

    static byte[] resource(String name) throws IOException {
        try (InputStream in = A1KeyManagerTest.class.getResourceAsStream("/certificates/" + name)) {
            return in.readAllBytes();
        }
    }

    static List<X509Certificate> fictitiousAuthorities() throws Exception {
        return CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(resource("ac-ficticia-chain.pem")))
                .stream().map(X509Certificate.class::cast).toList();
    }

    @Test
    void choosesTheA1AliasEvenWhenTheServerListsOtherIssuers() throws Exception {
        A1KeyManager keyManager = A1Certificate.open(resource("a1-end-only.pfx"), PASSWORD).keyManager();

        String alias = keyManager.chooseEngineClientAlias(new String[] {"RSA"}, OTHER_ISSUERS, null);

        assertThat(alias).isNotNull();
        assertThat(keyManager.chooseClientAlias(new String[] {"RSA"}, OTHER_ISSUERS, null)).isEqualTo(alias);
        assertThat(keyManager.chooseClientAlias(new String[] {"RSA"}, null, null)).isEqualTo(alias);
        assertThat(keyManager.getClientAliases("RSA", OTHER_ISSUERS)).containsExactly(alias);
        assertThat(keyManager.getCertificateChain(alias)[0].getSubjectX500Principal().getName()).contains("EMPRESA FICTICIA LTDA");
        assertThat(keyManager.getPrivateKey(alias)).isNotNull();
    }

    @Test
    void theJdkDefaultKeyManagerOffersNothingForTheSameIssuerList() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(new ByteArrayInputStream(resource("a1-end-only.pfx")), PASSWORD.toCharArray());
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, PASSWORD.toCharArray());
        X509KeyManager jdkDefault = (X509KeyManager) kmf.getKeyManagers()[0];

        assertThat(jdkDefault.chooseClientAlias(new String[] {"RSA"}, OTHER_ISSUERS, null)).isNull(); // the bug: an empty Certificate
    }

    @Test
    void aKeyOfAnotherTypeIsNotOffered() throws Exception {
        A1KeyManager keyManager = A1Certificate.open(resource("a1-end-only.pfx"), PASSWORD).keyManager();

        assertThat(keyManager.chooseEngineClientAlias(new String[] {"EC"}, OTHER_ISSUERS, null)).isNull();
        assertThat(keyManager.getCertificateChain("other")).isNull();
        assertThat(keyManager.chooseEngineServerAlias("RSA", null, null)).isNull();
    }

    @Test
    void theChainIsCompletedWhenThePfxBringsOnlyTheEndCertificate() throws Exception {
        A1Certificate certificate = A1Certificate.open(resource("a1-end-only.pfx"), PASSWORD);
        assertThat(certificate.presentedChainLength()).isEqualTo(1); // no ICP-Brasil bundle packaged: nothing to add
        assertThat(certificate.handshakeDiagnostics())
                .isEqualTo("chain=1 issuer=\"CN=AC INTERMEDIARIA FICTICIA DE TESTE,O=AC FICTICIA DE TESTE,C=BR\" rootIncluded=false")
                .doesNotContain("EMPRESA").doesNotContain("11222333000181");

        X509Certificate[] completed = CertificateChains.complete(new X509Certificate[] {certificate.x509()},
                fictitiousAuthorities().reversed()); // order of the known authorities doesn't matter

        assertThat(completed).hasSize(3);
        assertThat(completed[1].getSubjectX500Principal().getName()).contains("AC INTERMEDIARIA FICTICIA");
        assertThat(completed[2].getSubjectX500Principal().getName()).contains("AC RAIZ FICTICIA");
        assertThat(CertificateChains.isSelfSigned(completed[2])).isTrue();
    }

    @Test
    void anAuthorityWithTheSameNameButAnotherKeyIsNotTakenAsTheIssuer() throws Exception {
        A1Certificate certificate = A1Certificate.open(resource("a1-end-only.pfx"), PASSWORD);
        X509Certificate unrelated = A1Certificate.open(A1CertificateTest.testPfx(), "teste123").x509();

        assertThat(CertificateChains.complete(new X509Certificate[] {certificate.x509()}, List.of(unrelated))).hasSize(1);
    }

    @Test
    void aPfxWithTheWholeChainKeepsIt() throws Exception {
        A1Certificate certificate = A1Certificate.open(resource("a1-full-chain.pfx"), PASSWORD);

        assertThat(certificate.presentedChainLength()).isEqualTo(3);
        assertThat(certificate.handshakeDiagnostics()).startsWith("chain=3 ").endsWith("rootIncluded=true");
        assertThat(certificate.cnpj()).isEqualTo("11222333000181");
    }

    @Test
    void theServerReceivesTheA1EvenListingOtherIssuers() throws Exception {
        A1Certificate certificate = A1Certificate.open(resource("a1-end-only.pfx"), PASSWORD);

        assertThat(handshake(certificate.keyManager())).isEqualTo(1);
    }

    @Test
    void withTheJdkDefaultTheServerGetsNoCertificate() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(new ByteArrayInputStream(resource("a1-end-only.pfx")), PASSWORD.toCharArray());
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, PASSWORD.toCharArray());

        assertThatThrownBy(() -> handshake(kmf.getKeyManagers()[0])).hasRootCauseInstanceOf(SSLHandshakeException.class);
    }

    /** A local server that demands a client certificate and lists only an unrelated CA; returns the chain length it got. */
    private static int handshake(KeyManager clientKeyManager) throws Exception {
        KeyStore serverStore = KeyStore.getInstance("PKCS12");
        serverStore.load(new ByteArrayInputStream(resource("tls-server.pfx")), PASSWORD.toCharArray());
        KeyManagerFactory serverKmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        serverKmf.init(serverStore, PASSWORD.toCharArray());
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(serverKmf.getKeyManagers(), new TrustManager[] {new AnyTrust(new X509Certificate[] {unrelatedAuthority()})}, null);
        SSLContext clientContext = SSLContext.getInstance("TLS");
        clientContext.init(new KeyManager[] {clientKeyManager}, new TrustManager[] {new AnyTrust(new X509Certificate[0])}, null);

        try (SSLServerSocket server = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            server.setNeedClientAuth(true);
            CompletableFuture<Integer> received = CompletableFuture.supplyAsync(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    socket.setSoTimeout(10_000);
                    socket.startHandshake();
                    int length = socket.getSession().getPeerCertificates().length;
                    socket.getOutputStream().write(1);
                    socket.getOutputStream().flush();
                    return length;
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
            try (SSLSocket client = (SSLSocket) clientContext.getSocketFactory()
                    .createSocket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
                client.setSoTimeout(10_000);
                client.startHandshake();
                client.getInputStream().read();
            } catch (IOException ignored) {
                // the server's verdict is what counts
            }
            return received.get(15, TimeUnit.SECONDS);
        }
    }

    /** A self-signed certificate that has nothing to do with the A1's chain - the only CA the test server lists. */
    private static X509Certificate unrelatedAuthority() throws Exception {
        return A1Certificate.open(A1CertificateTest.testPfx(), "teste123").x509();
    }

    /** Test-only trust: accepts any peer and advertises {@code issuers} as the accepted CAs. */
    private record AnyTrust(X509Certificate[] issuers) implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return issuers.clone();
        }
    }
}
