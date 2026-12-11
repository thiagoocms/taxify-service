package br.com.cshub.taxify.domain.dominioexport;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes the XML for the Domínio (spec 2026-12-10, XES-RN-09 to 11): the bytes of the base file with <b>only</b> the digit of
 * {@code det[nItem]/prod/CFOP} changed - never a reserialization, which would change spaces, prefixes, the signature
 * block and the rest. The base is checked first with StAX (XXE off) against the items stored for the note (XES-RN-10);
 * the positions of the swap come from a scan of the bytes by the order of the {@code det}, and the result is checked
 * again (same size, differences only on the swapped digits, every CFOP written is an exit one). Pure: bytes in, bytes out.
 */
public final class CfopMirrorWriter {

    /** Why the base file does not agree with the items of the note (the {@code kind} of the log). */
    public enum Kind {
        MISSING_ITEM, EXTRA_DET, CFOP_MISMATCH, NO_CFOP, MULTIPLE_CFOP
    }

    /** The file differs from the stored items; carries ids only. */
    public static final class InconsistentException extends Exception {
        private final Kind kind;
        private final Integer itemNumber;

        InconsistentException(Kind kind, Integer itemNumber) {
            super(kind.name(), null, false, false);
            this.kind = kind;
            this.itemNumber = itemNumber;
        }

        public Kind kind() {
            return kind;
        }

        public Integer itemNumber() {
            return itemNumber;
        }
    }

    /** A programming error: what was written is not what the rules allow (XES-RN-09). */
    public static final class GuardException extends RuntimeException {
        private final Integer itemNumber;

        GuardException(Integer itemNumber) {
            super("mirror guard", null, false, false);
            this.itemNumber = itemNumber;
        }

        public Integer itemNumber() {
            return itemNumber;
        }
    }

    /** What the note stores for one item: the CFOP in effect and, when it was rectified, the mirror to write. */
    public record ItemExpectation(String effectiveCfop, String mirrorCfop) {
    }

    private record Det(int itemNumber, List<String> cfops) {
    }

    private static final Pattern DET_OPEN = Pattern.compile("<(?:[A-Za-z_][\\w.-]*:)?det(?=[\\s>/])");
    private static final Pattern DET_CLOSE = Pattern.compile("</(?:[A-Za-z_][\\w.-]*:)?det\\s*>");
    private static final Pattern CFOP = Pattern.compile(
            "<((?:[A-Za-z_][\\w.-]*:)?CFOP)\\s*>(\\s*)(\\d{4})(\\s*)</\\1\\s*>");

    private CfopMirrorWriter() {
    }

    /**
     * @param base     the bytes of the base file (the rectified one)
     * @param expected the stored items by {@code nItem}: every {@code det} must have one and every item a {@code det}
     * @return the bytes to put in the ZIP; the same array when no item is mirrored
     * @throws InconsistentException the file and the stored items disagree (XES-RN-10)
     * @throws Exception             the file is not a readable XML
     */
    public static byte[] write(byte[] base, Map<Integer, ItemExpectation> expected) throws Exception {
        List<Det> dets = readDets(base);
        check(dets, expected);
        boolean anyMirror = expected.values().stream().anyMatch(item -> item.mirrorCfop() != null);
        if (!anyMirror) {
            return base;
        }
        byte[] result = swap(base, dets, expected);
        guard(base, result, dets, expected);
        return result;
    }

    // ------------------------------------------------------------------ StAX: what the file says

    private static List<Det> readDets(byte[] xml) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
        List<Det> dets = new ArrayList<>();
        try {
            List<String> cfops = null;
            int depthInProd = 0;
            boolean inDet = false;
            int itemNumber = 0;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    String name = reader.getLocalName();
                    if ("det".equals(name)) {
                        inDet = true;
                        cfops = new ArrayList<>();
                        itemNumber = parseItem(reader.getAttributeValue(null, "nItem"));
                    } else if (inDet && "prod".equals(name)) {
                        depthInProd = 1;
                    } else if (depthInProd == 1 && "CFOP".equals(name)) {
                        cfops.add(reader.getElementText().strip());
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    String name = reader.getLocalName();
                    if ("prod".equals(name)) {
                        depthInProd = 0;
                    } else if ("det".equals(name) && inDet) {
                        dets.add(new Det(itemNumber, cfops));
                        inDet = false;
                    }
                }
            }
        } finally {
            reader.close();
        }
        return dets;
    }

    private static int parseItem(String nItem) {
        try {
            return nItem == null ? -1 : Integer.parseInt(nItem.strip());
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    /** XES-RN-10: every det has a stored item and the one CFOP it carries equals the stored one; every item has a det. */
    private static void check(List<Det> dets, Map<Integer, ItemExpectation> expected) throws InconsistentException {
        List<Integer> seen = new ArrayList<>();
        for (Det det : dets) {
            ItemExpectation item = expected.get(det.itemNumber());
            if (item == null || seen.contains(det.itemNumber())) {
                throw new InconsistentException(Kind.EXTRA_DET, det.itemNumber());
            }
            seen.add(det.itemNumber());
            if (det.cfops().isEmpty()) {
                throw new InconsistentException(Kind.NO_CFOP, det.itemNumber());
            }
            if (det.cfops().size() > 1) {
                throw new InconsistentException(Kind.MULTIPLE_CFOP, det.itemNumber());
            }
            if (!det.cfops().get(0).equals(strip(item.effectiveCfop()))) {
                throw new InconsistentException(Kind.CFOP_MISMATCH, det.itemNumber());
            }
        }
        for (Integer itemNumber : expected.keySet()) {
            if (!seen.contains(itemNumber)) {
                throw new InconsistentException(Kind.MISSING_ITEM, itemNumber);
            }
        }
    }

    // ------------------------------------------------------------------ the swap on the bytes

    /** One byte per char (ISO-8859-1), so a position in the text is the same position in the bytes. */
    private static byte[] swap(byte[] base, List<Det> dets, Map<Integer, ItemExpectation> expected) throws InconsistentException {
        String text = maskCommentsAndCdata(new String(base, StandardCharsets.ISO_8859_1));
        List<int[]> ranges = detRanges(text);
        if (ranges.size() != dets.size()) {
            throw new InconsistentException(Kind.EXTRA_DET, null);
        }
        byte[] result = Arrays.copyOf(base, base.length);
        for (int index = 0; index < dets.size(); index++) {
            Det det = dets.get(index);
            String mirror = expected.get(det.itemNumber()).mirrorCfop();
            Matcher found = CFOP.matcher(text).region(ranges.get(index)[0], ranges.get(index)[1]);
            if (!found.find()) {
                throw new InconsistentException(Kind.NO_CFOP, det.itemNumber());
            }
            if (mirror == null) {
                continue;
            }
            int start = found.start(3);
            for (int offset = 0; offset < 4; offset++) {
                result[start + offset] = (byte) mirror.charAt(offset);
            }
        }
        return result;
    }

    private static List<int[]> detRanges(String text) {
        List<int[]> ranges = new ArrayList<>();
        Matcher open = DET_OPEN.matcher(text);
        Matcher close = DET_CLOSE.matcher(text);
        int from = 0;
        while (open.find(from)) {
            if (!close.find(open.end())) {
                break;
            }
            ranges.add(new int[]{open.end(), close.start()});
            from = close.end();
        }
        return ranges;
    }

    /** Comments and CDATA blocks become spaces of the same length: a {@code <det} or a CFOP inside them is not markup. */
    private static String maskCommentsAndCdata(String text) {
        StringBuilder masked = new StringBuilder(text);
        maskBetween(text, masked, "<!--", "-->");
        maskBetween(text, masked, "<![CDATA[", "]]>");
        return masked.toString();
    }

    private static void maskBetween(String text, StringBuilder masked, String open, String close) {
        int from = 0;
        while (true) {
            int start = text.indexOf(open, from);
            if (start < 0) {
                return;
            }
            int end = text.indexOf(close, start + open.length());
            int stop = end < 0 ? text.length() : end + close.length();
            for (int index = start; index < stop; index++) {
                masked.setCharAt(index, ' ');
            }
            from = stop;
        }
    }

    // ------------------------------------------------------------------ the final guard (XES-RN-09)

    private static void guard(byte[] base, byte[] result, List<Det> dets, Map<Integer, ItemExpectation> expected) {
        if (result.length != base.length) {
            throw new GuardException(null);
        }
        int differences = 0;
        for (int index = 0; index < base.length; index++) {
            if (base[index] != result[index]) {
                differences++;
            }
        }
        long mirrored = expected.values().stream().filter(item -> item.mirrorCfop() != null).count();
        if (differences > mirrored) {
            throw new GuardException(null);
        }
        try {
            for (Det det : readDets(result)) {
                String written = det.cfops().get(0);
                ItemExpectation item = expected.get(det.itemNumber());
                boolean ok = item.mirrorCfop() == null ? written.equals(strip(item.effectiveCfop()))
                        : written.equals(item.mirrorCfop()) && CfopMirror.isExitCfop(written);
                if (!ok) {
                    throw new GuardException(det.itemNumber());
                }
            }
        } catch (XMLStreamException unreadable) {
            throw new GuardException(null);
        }
    }

    private static String strip(String cfop) {
        return cfop == null ? "" : cfop.replaceAll("\\s+", "");
    }
}
