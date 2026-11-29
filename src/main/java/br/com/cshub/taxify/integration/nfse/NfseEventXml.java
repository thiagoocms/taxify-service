package br.com.cshub.taxify.integration.nfse;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.first;

/**
 * An event of the national NFS-e (Ambiente Nacional / ADN) read from its XML - only reading, no rule. Layout of the
 * national standard (schemas {@code evento_v1.00.xsd}, {@code pedRegEvento_v1.00.xsd} and {@code tiposEventos_v1.00.xsd}
 * of the "Leiautes da NFS-e" published at gov.br/nfse - Documentação técnica):
 * <pre>
 * evento (xmlns http://www.sped.fazenda.gov.br/nfse)
 *   infEvento Id="EVT..." : verAplic, ambGer, nSeqEvento, dhProc, nDFe,
 *     pedRegEvento/infPedReg Id="PRE" + chNFSe(50) + tpEvento(6) + nPedRegEvento(3) :
 *       tpAmb, verAplic, dhEvento, CNPJAutor | CPFAutor, chNFSe, nPedRegEvento,
 *       e{tpEvento} (e101101 cancelamento, e105102 cancelamento por substituição, ...): xDesc, cMotivo, xMotivo, ...
 * </pre>
 * The {@code evento} is what the Ambiente Nacional issues once it has registered the request ({@code pedRegEvento}), so
 * it is a registered event - the same reading {@code NfseAdnService} makes of the events it receives.
 *
 * @param accessKey     chNFSe (50 digits), null when missing
 * @param type          the 6 digits of the {@code e{tpEvento}} group (or of the request Id), null when missing
 * @param authorDocument digits of CNPJAutor (else CPFAutor), null when missing
 * @param eventAt       infPedReg/dhEvento as written (else infEvento/dhProc), null when missing
 */
public record NfseEventXml(String accessKey, String type, String description, Integer sequence, String eventAt,
                           String text, String authorDocument) {

    public static final String NAMESPACE = "http://www.sped.fazenda.gov.br/nfse";
    private static final Pattern GROUP = Pattern.compile("^e(\\d{6})$");
    private static final Pattern REQUEST_ID = Pattern.compile("^PRE\\d{50}(\\d{6})\\d*$");
    private static final Pattern KEY = Pattern.compile("^\\d{50}$");

    /** Whether {@code root} is an {@code evento} of the national NFS-e (by its namespace). */
    public static boolean isNationalEvent(Element root) {
        return root != null && "evento".equals(localName(root)) && NAMESPACE.equals(root.getNamespaceURI());
    }

    /** Empty when {@code root} is not an {@code evento} of the national NFS-e. */
    public static Optional<NfseEventXml> read(Element root) {
        if (!isNationalEvent(root)) {
            return Optional.empty();
        }
        Element infEvento = child(root, "infEvento");
        Element request = first(infEvento, "infPedReg");
        String key = digits(directText(request, "chNFSe"));
        Element group = eventGroup(request);
        String author = directText(request, "CNPJAutor");
        if (author == null) {
            author = directText(request, "CPFAutor");
        }
        String eventAt = directText(request, "dhEvento");
        if (eventAt == null) {
            eventAt = directText(infEvento, "dhProc");
        }
        Integer sequence = number(directText(infEvento, "nSeqEvento"));
        if (sequence == null) {
            sequence = number(directText(request, "nPedRegEvento"));
        }
        return Optional.of(new NfseEventXml(key != null && KEY.matcher(key).matches() ? key : null, type(request, group),
                directText(group, "xDesc"), sequence, eventAt, directText(group, "xMotivo"), digits(author)));
    }

    private static Element eventGroup(Element request) {
        if (request == null) {
            return null;
        }
        for (Node child = request.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && GROUP.matcher(localName(element)).matches()) {
                return element;
            }
        }
        return null;
    }

    private static String type(Element request, Element group) {
        if (group != null) {
            Matcher matcher = GROUP.matcher(localName(group));
            if (matcher.matches()) {
                return matcher.group(1);
            }
        }
        String id = request == null ? null : request.getAttribute("Id");
        Matcher matcher = id == null ? null : REQUEST_ID.matcher(id.strip());
        return matcher != null && matcher.matches() ? matcher.group(1) : null;
    }

    private static Element child(Element parent, String localName) {
        if (parent == null) {
            return null;
        }
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && localName.equals(localName(element))) {
                return element;
            }
        }
        return null;
    }

    private static String directText(Element parent, String localName) {
        Element element = child(parent, localName);
        if (element == null) {
            return null;
        }
        String text = element.getTextContent().strip();
        return text.isEmpty() ? null : text;
    }

    private static Integer number(String value) {
        try {
            return value == null ? null : Integer.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String digits(String value) {
        if (value == null) {
            return null;
        }
        String digits = value.replaceAll("\\D", "");
        return digits.isEmpty() ? null : digits;
    }

    private static String localName(Element element) {
        return element.getLocalName() == null ? element.getNodeName() : element.getLocalName();
    }
}
