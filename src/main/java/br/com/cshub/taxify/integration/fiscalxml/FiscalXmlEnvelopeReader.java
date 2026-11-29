package br.com.cshub.taxify.integration.fiscalxml;

import br.com.cshub.taxify.enumerated.FiscalXmlKind;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.integration.nfse.NfseEventXml;
import br.com.cshub.taxify.integration.nfse.NfseXml;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.first;
import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.text;

/**
 * Reads the {@link FiscalXmlEnvelope} of an XML of the cursor capture (NSU-RN-03, 04, 25) with the XXE-hardened DOM
 * parser and nothing else: no file, no log, no exception message (NSU-RN-36 - the message of a parser error can quote
 * the XML). A file that does not open or is no fiscal XML is {@link FiscalXmlKind#UNREADABLE}.
 *
 * <p>Reference instant (NSU-RN-25): {@code ide/dhEmi} (layout 4.00), else {@code ide/dEmi} (older layouts, the start of
 * the day in Recife), else the authorization ({@code infProt/dhRecbto}); for an event, {@code infEvento/dhEvento}; for
 * an NFS-e, its issue date (local time of Recife when the layout has no offset); for an event of the national NFS-e
 * ({@link NfseEventXml}), {@code infPedReg/dhEvento}. An instant with an offset is kept as
 * the instant it names, so the comparison with the limit is in Recife (CT-NSU-19).
 */
@Component
public class FiscalXmlEnvelopeReader {

    public static final ZoneId RECIFE = ZoneId.of("America/Recife");
    private static final String NFE_MODEL = "55";
    private static final String NFCE_MODEL = "65";
    private static final String CTE_MODEL = "57";
    private static final String CTE_OS_MODEL = "67";

    /**
     * N2-RN-29: the version of the reader, raised with every fix of it. A read failure recorded with an older version is
     * tried again by the automatic reprocess (N2-RN-32).
     */
    public static final int VERSION = 1;

    public FiscalXmlEnvelope read(byte[] xml) {
        if (xml == null || xml.length == 0) {
            return FiscalXmlEnvelope.unreadable(ReadFailureReason.EMPTY_FILE, null);
        }
        boolean nfse = NfseXml.looksLikeNfse(xml);
        Document document;
        try {
            document = FiscalXmlDomParser.parse(xml);
        } catch (Exception e) {
            // not well formed: no root to tell (N2-RN-30)
            return FiscalXmlEnvelope.unreadable(nfse ? ReadFailureReason.NFSE_UNPARSED : ReadFailureReason.NOT_XML, null);
        }
        Element root = document.getDocumentElement();
        String rootName = root == null ? "" : localName(root);
        String rootNamespace = root == null ? null : root.getNamespaceURI();
        try {
            FiscalXmlEnvelope envelope = NfseEventXml.isNationalEvent(root) ? nfseEvent(root)
                    : nfse ? nfse(xml) : classify(document, root, rootName);
            return envelope.withRoot(rootName, rootNamespace);
        } catch (Exception e) {
            return FiscalXmlEnvelope.unreadable(nfse ? ReadFailureReason.NFSE_UNPARSED : ReadFailureReason.UNKNOWN_ROOT, rootName)
                    .withRoot(rootName, rootNamespace);
        }
    }

    private FiscalXmlEnvelope classify(Document document, Element root, String rootName) {
        if (rootName.startsWith("procEvento") || "evento".equals(rootName)) {
            return event(root, rootName);
        }
        if ("CFe".equals(rootName) || first(document, "infCFe") != null) {
            return FiscalXmlEnvelope.of(FiscalXmlKind.CFE);
        }
        // the CT-e first: its infDoc lists the carried NF-e as infNFe/chave
        Element infCte = first(document, "infCte");
        if (infCte != null) {
            return transport(document, infCte);
        }
        Element infNFe = first(document, "infNFe");
        if (infNFe != null) {
            return goodsInvoice(document, infNFe);
        }
        return FiscalXmlEnvelope.unreadable(ReadFailureReason.UNKNOWN_ROOT, rootName);
    }

    private FiscalXmlEnvelope goodsInvoice(Document document, Element infNFe) {
        Element ide = first(infNFe, "ide");
        String model = trimmed(text(ide, "mod"));
        FiscalXmlKind kind = NFE_MODEL.equals(model) ? FiscalXmlKind.NFE : NFCE_MODEL.equals(model) ? FiscalXmlKind.NFCE
                : FiscalXmlKind.UNSUPPORTED;
        Set<String> participants = new HashSet<>();
        addDocument(participants, first(infNFe, "emit"));
        addDocument(participants, first(infNFe, "dest"));
        Instant reference = issueInstant(ide, first(document, "infProt"));
        return new FiscalXmlEnvelope(kind, accessKey(infNFe.getAttribute("Id")), participants, reference);
    }

    private FiscalXmlEnvelope transport(Document document, Element infCte) {
        Element ide = first(infCte, "ide");
        String model = trimmed(text(ide, "mod"));
        if (CTE_OS_MODEL.equals(model)) {
            return FiscalXmlEnvelope.unsupportedCteOs();
        }
        if (!CTE_MODEL.equals(model)) {
            return FiscalXmlEnvelope.of(FiscalXmlKind.UNSUPPORTED);
        }
        Set<String> participants = new HashSet<>();
        for (String group : new String[]{"emit", "rem", "exped", "receb", "dest"}) {
            addDocument(participants, first(infCte, group));
        }
        addDocument(participants, ide == null ? null : first(ide, "toma4"));
        Instant reference = issueInstant(ide, first(document, "infProt"));
        return new FiscalXmlEnvelope(FiscalXmlKind.CTE, accessKey(infCte.getAttribute("Id")), participants, reference);
    }

    private FiscalXmlEnvelope event(Element root, String rootName) {
        Element evento = first(root, "evento");
        Element infEvento = first(evento != null ? evento : root, "infEvento");
        if (infEvento == null) {
            return FiscalXmlEnvelope.unreadable(ReadFailureReason.EVENT_WITHOUT_KEY, rootName);
        }
        String key = trimmed(text(infEvento, "chNFe"));
        if (key == null) {
            key = trimmed(text(infEvento, "chCTe"));
        }
        if (key == null) {
            return FiscalXmlEnvelope.unreadable(ReadFailureReason.EVENT_WITHOUT_KEY, rootName);
        }
        Set<String> participants = new HashSet<>();
        addDigits(participants, directText(infEvento, "CNPJ"));
        addDigits(participants, directText(infEvento, "CPF"));
        return new FiscalXmlEnvelope(FiscalXmlKind.EVENT, digits(key), participants, instant(text(infEvento, "dhEvento")));
    }

    /** An event of the national NFS-e (chNFSe, the author, infPedReg/dhEvento) - read like the NF-e/CT-e events. */
    private FiscalXmlEnvelope nfseEvent(Element root) {
        NfseEventXml event = NfseEventXml.read(root).orElseThrow();
        if (event.accessKey() == null) {
            return FiscalXmlEnvelope.unreadable(ReadFailureReason.EVENT_WITHOUT_KEY, localName(root));
        }
        Set<String> participants = new HashSet<>();
        addDigits(participants, event.authorDocument());
        return new FiscalXmlEnvelope(FiscalXmlKind.EVENT, event.accessKey(), participants, instant(event.eventAt()));
    }

    private FiscalXmlEnvelope nfse(byte[] xml) {
        Optional<NfseXml> parsed = NfseXml.parse(xml);
        if (parsed.isEmpty()) {
            return FiscalXmlEnvelope.unreadable(ReadFailureReason.NFSE_UNPARSED, null);
        }
        NfseXml nfse = parsed.get();
        Set<String> participants = new HashSet<>();
        addDigits(participants, nfse.prestadorDocumento());
        addDigits(participants, nfse.tomadorDocumento());
        LocalDateTime issued = nfse.issueDate();
        Instant reference = issued != null ? issued.atZone(RECIFE).toInstant()
                : nfse.competence() == null ? null : nfse.competence().atStartOfDay(RECIFE).toInstant();
        return new FiscalXmlEnvelope(FiscalXmlKind.NFSE, nfse.accessKey(), participants, reference);
    }

    private static Instant issueInstant(Element ide, Element infProt) {
        Instant issued = instant(text(ide, "dhEmi"));
        if (issued != null) {
            return issued;
        }
        Instant day = dateInstant(text(ide, "dEmi"));
        if (day != null) {
            return day;
        }
        return instant(text(infProt, "dhRecbto"));
    }

    /** "2026-10-01T00:00:00-03:00" is the instant it names; without an offset, the local time of Recife. */
    static Instant instant(String value) {
        String text = trimmed(value);
        if (text == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return LocalDateTime.parse(text).atZone(RECIFE).toInstant();
            } catch (DateTimeParseException ignored) {
                return dateInstant(text);
            }
        }
    }

    private static Instant dateInstant(String value) {
        String text = trimmed(value);
        if (text == null) {
            return null;
        }
        try {
            return LocalDate.parse(text).atStartOfDay(RECIFE).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** The CNPJ (else CPF) right under the group - the group's own document, not one of a nested address. */
    private static void addDocument(Set<String> participants, Element group) {
        if (group == null) {
            return;
        }
        String cnpj = directText(group, "CNPJ");
        addDigits(participants, cnpj != null ? cnpj : directText(group, "CPF"));
    }

    private static String directText(Element parent, String localName) {
        for (org.w3c.dom.Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && localName.equals(localName(element))) {
                return trimmed(element.getTextContent());
            }
        }
        return null;
    }

    private static void addDigits(Set<String> participants, String document) {
        String digits = digits(document);
        if (digits != null) {
            participants.add(digits);
        }
    }

    private static String accessKey(String id) {
        return digits(id);
    }

    private static String digits(String value) {
        if (value == null) {
            return null;
        }
        String digits = value.replaceAll("\\D", "");
        return digits.isEmpty() ? null : digits;
    }

    private static String trimmed(String value) {
        if (value == null) {
            return null;
        }
        String text = value.strip();
        return text.isEmpty() ? null : text;
    }

    private static String localName(Element element) {
        return element.getLocalName() == null ? element.getNodeName() : element.getLocalName();
    }
}
