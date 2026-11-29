package br.com.cshub.taxify.domain.capture.cte;

/**
 * The NSU of the CT-e distribution (CTD-RN-04): 15 digits ({@code TNSU} of {@code PL_CTeDistDFe_100}), compared as a
 * number and never moving back. Pure.
 */
public record CteNsu(long value) implements Comparable<CteNsu> {

    public static final int LENGTH = 15;
    public static final CteNsu ZERO = new CteNsu(0);
    private static final long MAX = 999_999_999_999_999L;

    public CteNsu {
        if (value < 0 || value > MAX) {
            throw new IllegalArgumentException("NSU out of range");
        }
    }

    /** The NSU of a text with 1 to 15 digits (surrounding blanks ignored); null for anything else. */
    public static CteNsu parse(String text) {
        if (text == null) {
            return null;
        }
        String digits = text.strip();
        if (digits.isEmpty() || digits.length() > LENGTH || !digits.chars().allMatch(Character::isDigit)) {
            return null;
        }
        return new CteNsu(Long.parseLong(digits));
    }

    /** The stored NSU, or zero when the text is no NSU (a row never read). */
    public static CteNsu parseOrZero(String text) {
        CteNsu parsed = parse(text);
        return parsed == null ? ZERO : parsed;
    }

    public boolean isAfter(CteNsu other) {
        return other == null || value > other.value;
    }

    /** CTD-RN-04: the NSU never moves back - the larger of the two. */
    public CteNsu advancedTo(CteNsu candidate) {
        return candidate != null && candidate.isAfter(this) ? candidate : this;
    }

    /** The 15-digit text sent to SEFAZ and stored. */
    public String text() {
        return String.format("%015d", value);
    }

    @Override
    public int compareTo(CteNsu other) {
        return Long.compare(value, other.value);
    }

    @Override
    public String toString() {
        return text();
    }
}
