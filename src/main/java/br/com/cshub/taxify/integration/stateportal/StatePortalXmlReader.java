package br.com.cshub.taxify.integration.stateportal;

import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDomParser;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * Classifies one file of a state portal package (spec 2026-12-04, PES-RN-08), by the name and then by the content:
 * <ol>
 *   <li>a name ending in {@code _cteAtz.xml} or {@code _RegPassag.xml}: ignored and counted (P-PES-10), never parsed;</li>
 *   <li>{@code nfeProc} (or {@code NFe} with {@code protNFe}): a note, with what the routing needs;</li>
 *   <li>{@code procEventoNFe}: an event, with its key;</li>
 *   <li>any other XML: unsupported; a file that does not open: a parse error.</li>
 * </ol>
 * Parsed with {@link FiscalXmlDomParser} (no external entities, namespaces aware); the XML is never changed. Nothing is
 * logged here (the name inside a package carries the access key).
 */
public final class StatePortalXmlReader {

    public static final ZoneId RECIFE = ZoneId.of("America/Recife");

    public enum Kind { IGNORED_CTE_AUTHORIZED, IGNORED_PASSAGE_RECORD, NOTE, EVENT, UNSUPPORTED, PARSE_ERROR }

    /**
     * @param accessKey     44 digits (null when the note has none)
     * @param model         {@code ide/mod}
     * @param issuerCnpj    {@code emit/CNPJ}, only digits (null for a CPF issuer)
     * @param operationType {@code ide/tpNF}: "0" entrada, "1" saída
     * @param issueDate     the issue day in Recife ({@code dhEmi} with its offset, else {@code dEmi})
     */
    public record Entry(Kind kind, String accessKey, String model, String issuerCnpj, String operationType,
                        LocalDate issueDate) {

        static Entry of(Kind kind) {
            return new Entry(kind, null, null, null, null, null);
        }

        public boolean outbound() {
            return "1".equals(operationType);
        }
    }

    private StatePortalXmlReader() {
    }

    public static Entry read(String name, byte[] xml) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (lower.endsWith("_cteatz.xml")) {
            return Entry.of(Kind.IGNORED_CTE_AUTHORIZED);
        }
        if (lower.endsWith("_regpassag.xml")) {
            return Entry.of(Kind.IGNORED_PASSAGE_RECORD);
        }
        Document document;
        try {
            document = FiscalXmlDomParser.parse(xml);
        } catch (Exception e) {
            return Entry.of(Kind.PARSE_ERROR);
        }
        Element root = document.getDocumentElement();
        String rootName = root == null ? "" : localName(root);
        if ("procEventoNFe".equals(rootName)) {
            Element infEvento = FiscalXmlDom.first(root, "infEvento");
            String key = digits(FiscalXmlDom.text(infEvento, "chNFe"));
            return new Entry(Kind.EVENT, key, key != null && key.length() == 44 ? key.substring(20, 22) : null, null, null,
                    null);
        }
        boolean note = "nfeProc".equals(rootName)
                || ("NFe".equals(rootName) && FiscalXmlDom.first(document, "protNFe") != null);
        Element infNfe = note ? FiscalXmlDom.first(document, "infNFe") : null;
        if (infNfe == null) {
            return Entry.of(Kind.UNSUPPORTED);
        }
        Element ide = FiscalXmlDom.first(infNfe, "ide");
        Element emit = FiscalXmlDom.first(infNfe, "emit");
        String key = keyOf(document, infNfe);
        String issued = strip(FiscalXmlDom.text(ide, "dhEmi"));
        if (issued == null) {
            issued = strip(FiscalXmlDom.text(ide, "dEmi"));
        }
        return new Entry(Kind.NOTE, key, strip(FiscalXmlDom.text(ide, "mod")), digits(directText(emit, "CNPJ")),
                strip(FiscalXmlDom.text(ide, "tpNF")), issueDay(issued));
    }

    /** CT-PES-05: "2026-11-30T23:50:00-03:00" is 30/11 in Recife even with the server in UTC. */
    static LocalDate issueDay(String value) {
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).atZoneSameInstant(RECIFE).toLocalDate();
        } catch (DateTimeParseException e) {
            try {
                return value.length() == 10 ? LocalDate.parse(value) : LocalDateTime.parse(value).toLocalDate();
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }

    private static String keyOf(Document document, Element infNfe) {
        String id = infNfe.getAttribute("Id");
        String key = digits(id);
        if (key == null || key.length() != 44) {
            key = digits(FiscalXmlDom.text(FiscalXmlDom.first(document, "infProt"), "chNFe"));
        }
        return key != null && key.length() == 44 ? key : null;
    }

    private static String directText(Element parent, String localName) {
        if (parent == null) {
            return null;
        }
        for (org.w3c.dom.Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && localName.equals(localName(element))) {
                return element.getTextContent();
            }
        }
        return null;
    }

    private static String digits(String value) {
        if (value == null) {
            return null;
        }
        String digits = value.replaceAll("\\D", "");
        return digits.isEmpty() ? null : digits;
    }

    private static String strip(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String localName(Element element) {
        return element.getLocalName() == null ? element.getNodeName() : element.getLocalName();
    }
}
