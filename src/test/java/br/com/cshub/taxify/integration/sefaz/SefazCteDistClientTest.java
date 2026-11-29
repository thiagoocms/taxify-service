package br.com.cshub.taxify.integration.sefaz;

import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * B-CTD-02: the request of CTeDistribuicaoDFe as PL_CTeDistDFe_100 defines it (namespace, versao 1.00, distNSU) and the
 * answer read in memory - against a fake SEFAZ on localhost, never the real one. Fictitious CNPJ and documents.
 */
class SefazCteDistClientTest {

    private static final String CNPJ = "11222333000181";
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    static String zip(String xml) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(xml.getBytes(StandardCharsets.UTF_8));
        }
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    static String answer(String cStat, String ultNsu, String maxNsu, String docs) {
        return """
                <soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope"><soap:Body>
                <cteDistDFeInteresseResponse xmlns="http://www.portalfiscal.inf.br/cte/wsdl/CTeDistribuicaoDFe">
                <cteDistDFeInteresseResult>
                <retDistDFeInt xmlns="http://www.portalfiscal.inf.br/cte" versao="1.00">
                  <tpAmb>1</tpAmb><verAplic>1.0.0</verAplic><cStat>%s</cStat><xMotivo>Texto ficticio da SEFAZ</xMotivo>
                  <dhResp>2026-11-29T10:45:00</dhResp><ultNSU>%s</ultNSU><maxNSU>%s</maxNSU>%s
                </retDistDFeInt>
                </cteDistDFeInteresseResult></cteDistDFeInteresseResponse></soap:Body></soap:Envelope>
                """.formatted(cStat, ultNsu, maxNsu, docs);
    }

    @Test
    void theRequestFollowsTheOfficialSchema() {
        String envelope = SefazCteDistClient.envelope("1", "26", CNPJ, new CteNsu(123));

        assertThat(envelope).startsWith("<?xml")
                .contains("<cteDistDFeInteresse xmlns=\"http://www.portalfiscal.inf.br/cte/wsdl/CTeDistribuicaoDFe\"><cteDadosMsg>")
                .contains("<distDFeInt xmlns=\"http://www.portalfiscal.inf.br/cte\" versao=\"1.00\">")
                .contains("<tpAmb>1</tpAmb><cUFAutor>26</cUFAutor><CNPJ>11222333000181</CNPJ>")
                .contains("<distNSU><ultNSU>000000000000123</ultNSU></distNSU>")
                .doesNotContain("consNSU").doesNotContain("consChCTe");
    }

    @Test
    void nothingOutsideTheKnownShapesGoesIntoTheRequest() {
        assertThatThrownBy(() -> SefazCteDistClient.envelope("3", "26", CNPJ, CteNsu.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SefazCteDistClient.envelope("1", null, CNPJ, CteNsu.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SefazCteDistClient.envelope("1", "26", "1122233300018<", CteNsu.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SefazCteDistClient.envelope("1", "26", CNPJ, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsTheBatchUnzippingEachDocumentInMemory() throws IOException {
        String cte = "<cteProc xmlns=\"http://www.portalfiscal.inf.br/cte\" versao=\"4.00\"><CTe/></cteProc>";
        String event = "<procEventoCTe xmlns=\"http://www.portalfiscal.inf.br/cte\" versao=\"4.00\"/>";
        String body = answer("138", "000000000000002", "000000000000120", "<loteDistDFeInt>"
                + "<docZip NSU=\"000000000000001\" schema=\"procCTe_v4.00.xsd\">" + zip(cte) + "</docZip>"
                + "<docZip NSU=\"000000000000002\" schema=\"procEventoCTe_v4.00.xsd\">" + zip(event) + "</docZip>"
                + "<docZip NSU=\"000000000000003\" schema=\"procCTe_v4.00.xsd\">nao-e-base64-gzip</docZip>"
                + "</loteDistDFeInt>");

        SefazCteDistResponse response = SefazCteDistClient.parse(body.getBytes(StandardCharsets.UTF_8));

        assertThat(response.cStat()).isEqualTo("138");
        assertThat(response.ultNsu()).isEqualTo(new CteNsu(2));
        assertThat(response.maxNsu()).isEqualTo(new CteNsu(120));
        assertThat(response.caughtUp()).isFalse();
        assertThat(response.documents()).hasSize(3);
        assertThat(new String(response.documents().get(0).xml(), StandardCharsets.UTF_8)).isEqualTo(cte);
        assertThat(response.documents().get(1).schema()).isEqualTo("procEventoCTe_v4.00.xsd");
        assertThat(response.documents().get(2).xml()).isNull();
    }

    @Test
    void caughtUpWith137OrUltEqualsMax() throws IOException {
        assertThat(SefazCteDistClient.parse(answer("137", "000000000000009", "000000000000009", "")
                .getBytes(StandardCharsets.UTF_8)).caughtUp()).isTrue();
        assertThat(SefazCteDistClient.parse(answer("138", "000000000000120", "000000000000120", "")
                .getBytes(StandardCharsets.UTF_8)).caughtUp()).isTrue();
    }

    @Test
    void notXmlOrWithoutTheAnswerIsAConnectionFailureWithoutTheBody() {
        assertThatThrownBy(() -> SefazCteDistClient.parse("<html>erro</html".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IOException.class).hasMessage("SEFAZ answer is not XML");
        assertThatThrownBy(() -> SefazCteDistClient.parse("<x/>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IOException.class).hasMessage("SEFAZ answer without retDistDFeInt");
        // the NF-e namespace is not the CT-e one
        assertThatThrownBy(() -> SefazCteDistClient.parse(("<retDistDFeInt xmlns=\"http://www.portalfiscal.inf.br/nfe\">"
                + "<cStat>138</cStat></retDistDFeInt>").getBytes(StandardCharsets.UTF_8))).isInstanceOf(IOException.class);
    }

    @Test
    void aDtdIsRefused() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                + "<retDistDFeInt xmlns=\"http://www.portalfiscal.inf.br/cte\"><cStat>&x;</cStat></retDistDFeInt>";
        assertThatThrownBy(() -> SefazCteDistClient.parse(xxe.getBytes(StandardCharsets.UTF_8))).isInstanceOf(IOException.class);
    }

    @Test
    void aStatusThatIsNotDigitsIsDropped() throws IOException {
        assertThat(SefazCteDistClient.parse(answer("13A", "x", "", "").getBytes(StandardCharsets.UTF_8)))
                .satisfies(response -> {
                    assertThat(response.cStat()).isNull();
                    assertThat(response.ultNsu()).isNull();
                    assertThat(response.maxNsu()).isNull();
                });
    }

    @Test
    void postsSoap12OverHttp11ToTheConfiguredEndpoint() throws Exception {
        AtomicReference<String> request = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> protocol = new AtomicReference<>();
        String body = answer("137", "000000000000000", "000000000000000", "");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/CTeDistribuicaoDFe/CTeDistribuicaoDFe.asmx", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            protocol.set(exchange.getProtocol());
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        SefazCteProperties properties = new SefazCteProperties();
        properties.setProduction(false);
        properties.setHomologationUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/CTeDistribuicaoDFe/CTeDistribuicaoDFe.asmx");
        A1Certificate certificate = mock(A1Certificate.class);
        when(certificate.sslContext()).thenReturn(SSLContext.getDefault());

        SefazCteDistResponse response = new SefazCteDistClient(properties).fetch(certificate, "PE", CNPJ, new CteNsu(7));

        assertThat(response.cStat()).isEqualTo("137");
        assertThat(protocol.get()).isEqualTo("HTTP/1.1");
        assertThat(contentType.get()).startsWith("application/soap+xml");
        assertThat(request.get()).contains("<tpAmb>2</tpAmb><cUFAutor>26</cUFAutor><CNPJ>11222333000181</CNPJ>")
                .contains("<ultNSU>000000000000007</ultNSU>");
    }

    @Test
    void anHttpErrorIsAConnectionFailure() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        SefazCteProperties properties = new SefazCteProperties();
        properties.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        A1Certificate certificate = mock(A1Certificate.class);
        when(certificate.sslContext()).thenReturn(SSLContext.getDefault());

        assertThatThrownBy(() -> new SefazCteDistClient(properties).fetch(certificate, "PE", CNPJ, CteNsu.ZERO))
                .isInstanceOf(IOException.class).hasMessage("SEFAZ answered HTTP 500");
    }
}
