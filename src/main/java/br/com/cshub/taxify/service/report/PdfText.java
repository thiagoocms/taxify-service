package br.com.cshub.taxify.service.report;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.util.Locale;

/** Text helpers of the PDFs that use the base Helvetica font (WinAnsi) and show money the Brazilian way. */
public final class PdfText {

    private static final Locale PT_BR = Locale.of("pt", "BR");
    static final String DASH = "—";

    private PdfText() {
    }

    /** The base font has no arrow, emoji or other free-text characters: "->" for the arrow, "?" for what it can't show. */
    public static String safe(String text) {
        if (text == null) {
            return null;
        }
        CharsetEncoder encoder = Charset.forName("windows-1252").newEncoder();
        StringBuilder safe = new StringBuilder();
        text.replace("→", "->").codePoints().forEach(cp -> {
            String character = new String(Character.toChars(cp));
            safe.append(character.equals("\n") || encoder.canEncode(character) ? character : "?");
        });
        return safe.toString();
    }

    /** 1.234,50 - two decimals, HALF_UP only if the value comes with more places; null shows the dash. */
    public static String money(BigDecimal value) {
        return value == null ? DASH : String.format(PT_BR, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
    }

    /** At most {@code max} characters, with an ellipsis when cut. */
    public static String limit(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, Math.max(0, max - 1)) + "…";
    }
}
