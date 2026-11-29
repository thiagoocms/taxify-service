package br.com.cshub.taxify.integration.sefaz;

import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDomParser;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * SOAP 1.2 client of the Ambiente Nacional's CTeDistribuicaoDFe, method {@code cteDistDFeInteresse} (NT 2015.002 v1.05,
 * package PL_CTeDistDFe_100): asks for the documents after {@code ultNSU} ({@code distNSU}) of one CNPJ, authenticating
 * with the A1 of the CNPJ root (mutual TLS, HTTP/1.1 as in the NF-e - {@link SefazDistClient#httpClient}). Each
 * {@code docZip} is gzip + base64, unzipped in memory; nothing goes to disk. {@code consNSU} is not used (CTD-RN-03).
 *
 * <p>D-CTD-01 (a): {@code distDFeInt} in the namespace {@value #NS_CTE} with {@code versao="1.00"} ({@code distDFeInt_v1.00.xsd},
 * {@code TVerDistDFe}); the SOAP wrapper {@code cteDistDFeInteresse}/{@code cteDadosMsg} in {@value #NS_WSDL}, the
 * counterpart of the NF-e service (the WSDL itself is only served with a client certificate).
 */
@Component
public class SefazCteDistClient {

    static final String NS_CTE = "http://www.portalfiscal.inf.br/cte";
    static final String NS_WSDL = "http://www.portalfiscal.inf.br/cte/wsdl/CTeDistribuicaoDFe";
    static final String VERSION = "1.00";
    /** A CT-e is about 10 KB (NT 2015.002, 2.3): a document unzipping past this is refused, never kept in memory. */
    static final int MAX_DOCUMENT_BYTES = 5 * 1024 * 1024;

    private final SefazCteProperties properties;

    public SefazCteDistClient(SefazCteProperties properties) {
        this.properties = properties;
    }

    /**
     * @param uf   the company's UF (cUFAutor)
     * @param cnpj the company's own CNPJ (a branch asks with its own, signing with the head office's certificate)
     */
    public SefazCteDistResponse fetch(A1Certificate certificate, String uf, String cnpj, CteNsu ultNsu)
            throws IOException, GeneralSecurityException {
        return send(certificate, envelope(properties.tpAmb(), SefazDistClient.ufCode(uf), cnpj, ultNsu));
    }

    private SefazCteDistResponse send(A1Certificate certificate, String body) throws IOException, GeneralSecurityException {
        try (HttpClient http = SefazDistClient.httpClient(certificate.sslContext())) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(properties.endpoint()))
                    .timeout(Duration.ofSeconds(properties.getTimeoutSeconds()))
                    .header("Content-Type", "application/soap+xml; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IOException("SEFAZ answered HTTP " + response.statusCode());
            }
            return parse(response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while calling SEFAZ", e);
        }
    }

    /** Only known shapes go into the request (no XML from outside): an unknown UF, CNPJ or NSU never reaches SEFAZ. */
    static String envelope(String tpAmb, String cUfAutor, String cnpj, CteNsu ultNsu) {
        if (!"1".equals(tpAmb) && !"2".equals(tpAmb)) {
            throw new IllegalArgumentException("tpAmb");
        }
        if (cUfAutor == null || !cUfAutor.matches("\\d{2}")) {
            throw new IllegalArgumentException("cUFAutor");
        }
        if (cnpj == null || !cnpj.matches("\\d{14}")) {
            throw new IllegalArgumentException("CNPJ");
        }
        if (ultNsu == null) {
            throw new IllegalArgumentException("ultNSU");
        }
        return """
                <?xml version="1.0" encoding="utf-8"?>
                <soap12:Envelope xmlns:soap12="http://www.w3.org/2003/05/soap-envelope"><soap12:Body>\
                <cteDistDFeInteresse xmlns="%s"><cteDadosMsg>\
                <distDFeInt xmlns="%s" versao="%s"><tpAmb>%s</tpAmb><cUFAutor>%s</cUFAutor><CNPJ>%s</CNPJ>\
                <distNSU><ultNSU>%s</ultNSU></distNSU></distDFeInt>\
                </cteDadosMsg></cteDistDFeInteresse></soap12:Body></soap12:Envelope>"""
                .formatted(NS_WSDL, NS_CTE, VERSION, tpAmb, cUfAutor, cnpj, ultNsu.text());
    }

    /** {@code retDistDFeInt} wherever the SOAP wrapper puts it; a document that does not decode is kept as {@code null}. */
    static SefazCteDistResponse parse(byte[] body) throws IOException {
        org.w3c.dom.Document doc;
        try {
            doc = FiscalXmlDomParser.parse(body);
        } catch (Exception e) {
            throw new IOException("SEFAZ answer is not XML");
        }
        NodeList rets = doc.getElementsByTagNameNS(NS_CTE, "retDistDFeInt");
        if (rets.getLength() == 0) {
            throw new IOException("SEFAZ answer without retDistDFeInt");
        }
        Element ret = (Element) rets.item(0);
        List<SefazCteDistResponse.Document> documents = new ArrayList<>();
        NodeList zips = ret.getElementsByTagNameNS(NS_CTE, "docZip");
        for (int i = 0; i < zips.getLength(); i++) {
            Element zip = (Element) zips.item(i);
            documents.add(new SefazCteDistResponse.Document(zip.getAttribute("NSU"), zip.getAttribute("schema"),
                    unzip(zip.getTextContent())));
        }
        return new SefazCteDistResponse(digits(text(ret, "cStat")), CteNsu.parse(text(ret, "ultNSU")),
                CteNsu.parse(text(ret, "maxNSU")), documents);
    }

    /** null when the content is no base64 gzip, or unzips past {@link #MAX_DOCUMENT_BYTES}. */
    static byte[] unzip(String base64) {
        if (base64 == null) {
            return null;
        }
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(Base64.getMimeDecoder().decode(base64.strip())))) {
            byte[] data = in.readNBytes(MAX_DOCUMENT_BYTES + 1);
            return data.length > MAX_DOCUMENT_BYTES ? null : data;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private static String digits(String value) {
        return value == null || !value.matches("\\d{1,4}") ? null : value;
    }

    private static String text(Element parent, String tag) {
        NodeList nodes = parent.getElementsByTagNameNS(NS_CTE, tag);
        return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent().strip();
    }
}
