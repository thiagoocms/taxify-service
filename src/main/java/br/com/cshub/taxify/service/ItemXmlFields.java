package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.manualrectification.RectifiableField;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.first;

/**
 * Where each {@link RectifiableField} lives in the {@code det} of an NF-e and what the structure of that note allows
 * (MR-RN-03): a field is writable only when the tag exists and the new code stays in the same XML group - the same groups
 * the rectification by rule uses ({@link TaxCodeRectifier}). Nothing is inserted and no group is changed. Pure over the DOM.
 */
public final class ItemXmlFields {

    /** Why a field the phase allows cannot be written on this item: the key of the message and its arguments. */
    public record NotWritable(String messageKey, String... args) {
    }

    /** What the analyst can do with one field of one item; {@code options} are the codes of the group (empty = free text). */
    public record Writability(boolean writable, NotWritable reason, List<String> options) {

        static Writability yes(List<String> options) {
            return new Writability(true, null, options);
        }

        static Writability no(NotWritable reason, List<String> options) {
            return new Writability(false, reason, options);
        }
    }

    private ItemXmlFields() {
    }

    /** The element holding the field in the item; null = the note has no such tag there. */
    public static Element locate(Element det, RectifiableField field) {
        Element prod = first(det, "prod");
        Element imposto = first(det, "imposto");
        return switch (field) {
            case CFOP -> first(prod, "CFOP");
            case NCM -> first(prod, "NCM");
            case CEST -> first(prod, "CEST");
            case ORIGEM -> first(icms(imposto), "orig");
            case CST_ICMS -> first(icms(imposto), "CSOSN") != null ? null : first(icms(imposto), "CST");
            case CSOSN -> first(icms(imposto), "CSOSN");
            case ALIQUOTA_ICMS -> first(icms(imposto), "pICMS");
            case CST_IPI -> first(TaxCodeRectifier.groupOf(first(imposto, "IPI")), "CST");
            case ALIQUOTA_IPI -> first(TaxCodeRectifier.groupOf(first(imposto, "IPI")), "pIPI");
            case CST_PIS -> first(TaxCodeRectifier.groupOf(first(imposto, "PIS")), "CST");
            case ALIQUOTA_PIS -> first(TaxCodeRectifier.groupOf(first(imposto, "PIS")), "pPIS");
            case CST_COFINS -> first(TaxCodeRectifier.groupOf(first(imposto, "COFINS")), "CST");
            case ALIQUOTA_COFINS -> first(TaxCodeRectifier.groupOf(first(imposto, "COFINS")), "pCOFINS");
            case CST_IBSCBS -> first(first(imposto, "IBSCBS"), "CST");
            case CLASS_TRIB -> first(first(imposto, "IBSCBS"), "cClassTrib");
        };
    }

    /** The trimmed text of the field in the item; null when the tag is missing. */
    public static String valueOf(Element det, RectifiableField field) {
        Element element = locate(det, field);
        return element == null ? null : element.getTextContent().strip();
    }

    /**
     * MR-RN-03: whether the XML of this item lets the field take a new value. A field the phase keeps read-only is not
     * looked at here ({@link RectifiableField#manuallyEditable()}).
     */
    public static Writability writability(Element det, RectifiableField field) {
        Element element = locate(det, field);
        if (element == null) {
            return Writability.no(new NotWritable("manualRectification.field.tag.missing", field.label()), List.of());
        }
        if (field == RectifiableField.CLASS_TRIB) {
            return first(first(first(det, "imposto"), "IBSCBS"), "CST") == null
                    ? Writability.no(new NotWritable("manualRectification.field.ibscbs.group.missing"), List.of())
                    : Writability.yes(List.of());
        }
        Predicate<String> group = sameGroup(det, field);
        if (group == null) {
            return Writability.yes(List.of());
        }
        String current = element.getTextContent().strip();
        List<String> options = optionsOf(group, field);
        if (!group.test(current)) {
            options = List.of(current);
        }
        if (options.size() > 1) {
            return Writability.yes(options);
        }
        return Writability.no(new NotWritable("manualRectification.field.group.single", groupName(det, field), current), options);
    }

    /**
     * MR-RN-03 for a value: the new code belongs to the same group as the one in the XML (a CST), or starts with the CST of
     * IBS/CBS of the item (cClassTrib). Free fields (CFOP, NCM, CEST, origin) accept any value of the right format.
     */
    public static boolean acceptsValue(Element det, RectifiableField field, String value) {
        Element element = locate(det, field);
        if (element == null) {
            return false;
        }
        if (field == RectifiableField.CLASS_TRIB) {
            String cst = valueOf(det, RectifiableField.CST_IBSCBS);
            return cst != null && !cst.isEmpty() && value.startsWith(cst);
        }
        Predicate<String> group = sameGroup(det, field);
        return group == null || (group.test(element.getTextContent().strip()) && group.test(value));
    }

    /** The codes of the group of the field in this item (what a CST field can take); empty for a free field. */
    public static List<String> optionsOf(Element det, RectifiableField field) {
        Predicate<String> group = sameGroup(det, field);
        return group == null ? List.of() : optionsOf(group, field);
    }

    private static List<String> optionsOf(Predicate<String> group, RectifiableField field) {
        int digits = field == RectifiableField.CSOSN ? 3 : 2;
        List<String> options = new ArrayList<>();
        for (int code = 0; code < Math.pow(10, digits); code++) {
            String text = "%0" + digits + "d";
            String candidate = text.formatted(code);
            if (group.test(candidate)) {
                options.add(candidate);
            }
        }
        return options;
    }

    /** The predicate of the codes the group of the field holds; null = a free field. */
    private static Predicate<String> sameGroup(Element det, RectifiableField field) {
        Element imposto = first(det, "imposto");
        return switch (field) {
            case CST_ICMS, CSOSN -> {
                Element icms = icms(imposto);
                yield icms == null ? code -> false : TaxCodeRectifier.icmsAllowed(icms);
            }
            case CST_IPI -> {
                Element ipi = TaxCodeRectifier.groupOf(first(imposto, "IPI"));
                yield ipi == null ? code -> false : TaxCodeRectifier.ipiAllowed(ipi);
            }
            case CST_PIS -> pisCofins(imposto, "PIS");
            case CST_COFINS -> pisCofins(imposto, "COFINS");
            default -> null;
        };
    }

    private static Predicate<String> pisCofins(Element imposto, String tax) {
        Element group = TaxCodeRectifier.groupOf(first(imposto, tax));
        return group == null ? code -> false : TaxCodeRectifier.pisCofinsCodes(group, tax);
    }

    private static String groupName(Element det, RectifiableField field) {
        Element imposto = first(det, "imposto");
        Element group = switch (field) {
            case CST_ICMS, CSOSN -> icms(imposto);
            case CST_IPI -> TaxCodeRectifier.groupOf(first(imposto, "IPI"));
            case CST_PIS -> TaxCodeRectifier.groupOf(first(imposto, "PIS"));
            case CST_COFINS -> TaxCodeRectifier.groupOf(first(imposto, "COFINS"));
            default -> null;
        };
        return group == null ? "" : group.getLocalName();
    }

    private static Element icms(Element imposto) {
        return TaxCodeRectifier.groupOf(first(imposto, "ICMS"));
    }
}
