package br.com.cshub.taxify.domain.dominioexport;

import java.util.regex.Pattern;

/**
 * The "exit mirror" of a rectified entry CFOP (spec 2026-12-10, XES-RN-08): 1xxx becomes 5xxx, 2xxx 6xxx and 3xxx 7xxx - the
 * inverse of the Domínio's own conversion on import (5 to 1, 6 to 2, 7 to 3). Pure and mechanical: no CFOP is corrected
 * or guessed, and whether the mirror exists in the official CFOP table is not decided here (P-XES-02).
 */
public final class CfopMirror {

    private static final Pattern ENTRY = Pattern.compile("^[123]\\d{3}$");
    private static final Pattern EXIT = Pattern.compile("^[567]\\d{3}$");

    /** What became of one rectified CFOP. */
    public enum Status {
        /** An entry CFOP, with its mirror. */
        MIRRORED,
        /** The rule was registered with an exit CFOP (5, 6 or 7): the note stays out. */
        EXIT_CFOP,
        /** Not a 4-digit CFOP starting with 1, 2 or 3 (nor an exit one). */
        INVALID
    }

    /** @param mirror the mirror CFOP, only when {@link Status#MIRRORED} */
    public record Result(Status status, String mirror) {

        public boolean mirrored() {
            return status == Status.MIRRORED;
        }
    }

    private CfopMirror() {
    }

    /** @param rectified the rectified CFOP as stored; blanks are stripped, null and empty are invalid */
    public static Result mirror(String rectified) {
        String cfop = rectified == null ? "" : rectified.replaceAll("\\s+", "");
        if (ENTRY.matcher(cfop).matches()) {
            return new Result(Status.MIRRORED, (char) (cfop.charAt(0) + 4) + cfop.substring(1));
        }
        return new Result(EXIT.matcher(cfop).matches() ? Status.EXIT_CFOP : Status.INVALID, null);
    }

    /** True when the (stripped) CFOP is an exit one - what every CFOP written to the XML must be (XES-RN-09). */
    public static boolean isExitCfop(String cfop) {
        return cfop != null && EXIT.matcher(cfop).matches();
    }
}
