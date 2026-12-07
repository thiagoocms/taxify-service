package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.NoteTotals;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.XmlItem;
import br.com.cshub.taxify.domain.dominioexport.ItemAmounts;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDomParser;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the amounts the Domínio file needs from the <b>original</b> NF-e XML (DOM-RN-13): the totals ({@code ICMSTot},
 * {@code vNF}), the supplier's state registration and, per item ({@code det}), {@code vProd}, {@code vDesc},
 * {@code vFrete}, {@code vSeg}, {@code vOutro}, {@code vIPI}, {@code vICMSST}, {@code vFCPST} and the ICMS group. Nothing is
 * recalculated or rounded. The DOM parser is the shared XXE-hardened one ({@link FiscalXmlDomParser}); the XML is only read.
 */
public final class DominioXmlReader {

    /** What was read: the totals, the supplier's IE and the items by {@code nItem}. */
    public record NfeValues(NoteTotals totals, String supplierStateRegistration, Map<Integer, XmlItem> items) {
    }

    private DominioXmlReader() {
    }

    /** @throws Exception the XML is not a readable NF-e (the caller only keeps the class, never the message) */
    public static NfeValues read(byte[] xml) throws Exception {
        Element infNFe = firstDescendant(FiscalXmlDomParser.parse(xml).getDocumentElement(), "infNFe");
        if (infNFe == null) {
            throw new IllegalArgumentException("no infNFe");
        }
        Element icmsTot = path(infNFe, "total", "ICMSTot");
        if (icmsTot == null) {
            throw new IllegalArgumentException("no ICMSTot");
        }
        NoteTotals totals = new NoteTotals(decimal(icmsTot, "vNF"), new ItemAmounts(decimal(icmsTot, "vProd"),
                decimal(icmsTot, "vDesc"), decimal(icmsTot, "vFrete"), decimal(icmsTot, "vSeg"), decimal(icmsTot, "vOutro"),
                decimal(icmsTot, "vIPI"), decimal(icmsTot, "vST"), decimal(icmsTot, "vFCPST")));
        if (totals.noteTotal() == null) {
            throw new IllegalArgumentException("no vNF");
        }
        Element emit = child(infNFe, "emit");
        Map<Integer, XmlItem> items = new LinkedHashMap<>();
        for (Element det : children(infNFe, "det")) {
            XmlItem item = item(det);
            items.put(item.number(), item);
        }
        return new NfeValues(totals, emit == null ? null : text(emit, "IE"), items);
    }

    private static XmlItem item(Element det) {
        int number = Integer.parseInt(det.getAttribute("nItem").strip());
        Element prod = child(det, "prod");
        Element imposto = child(det, "imposto");
        Element icms = icmsGroup(imposto);
        Element ipiTrib = path(imposto, "IPI", "IPITrib");
        ItemAmounts amounts = new ItemAmounts(decimal(prod, "vProd"), decimal(prod, "vDesc"), decimal(prod, "vFrete"),
                decimal(prod, "vSeg"), decimal(prod, "vOutro"), decimal(ipiTrib, "vIPI"), decimal(icms, "vICMSST"),
                decimal(icms, "vFCPST"));
        return new XmlItem(number, text(prod, "CFOP"), amounts, decimal(icms, "vBC"), decimal(icms, "pICMS"),
                decimal(icms, "vICMS"), decimal(icms, "vBCST"));
    }

    /** The variant inside {@code imposto/ICMS} (ICMS00, ICMS10, ICMSSN101...). */
    private static Element icmsGroup(Element imposto) {
        Element icms = child(imposto, "ICMS");
        if (icms == null) {
            return null;
        }
        for (Node node = icms.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                return element;
            }
        }
        return null;
    }

    private static Element firstDescendant(Element root, String name) {
        if (name.equals(root.getLocalName())) {
            return root;
        }
        var found = root.getElementsByTagNameNS("*", name);
        return found.getLength() == 0 ? null : (Element) found.item(0);
    }

    private static Element path(Element start, String... names) {
        Element current = start;
        for (String name : names) {
            if (current == null) {
                return null;
            }
            current = child(current, name);
        }
        return current;
    }

    private static Element child(Element parent, String name) {
        if (parent == null) {
            return null;
        }
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getLocalName())) {
                return element;
            }
        }
        return null;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getLocalName())) {
                found.add(element);
            }
        }
        return found;
    }

    private static String text(Element parent, String name) {
        Element element = child(parent, name);
        if (element == null) {
            return null;
        }
        String value = element.getTextContent();
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static BigDecimal decimal(Element parent, String name) {
        String value = parent == null ? null : text(parent, name);
        return value == null ? null : new BigDecimal(value);
    }
}
