package br.com.cshub.taxify.domain.fiscaldocument;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * The UFs (states) of the supplier a Fronteira screen or rule is restricted to (spec 2026-12-30, FR-UF-01): canonical -
 * the 27 acronyms, upper case, no duplicate, in alphabetical order. A note matches when its issuer's UF is in the list
 * (FR-UF-02: a note without UF never does); an empty filter matches everything. Pure: no I/O, no message.
 */
public final class UfFilter {

    /** The 27 federative units. */
    public static final Set<String> VALID = Set.of("AC", "AL", "AP", "AM", "BA", "CE", "DF", "ES", "GO", "MA", "MT", "MS", "MG", "PA",
            "PB", "PR", "PE", "PI", "RJ", "RN", "RS", "RO", "RR", "SC", "SP", "SE", "TO");

    private static final UfFilter NONE = new UfFilter(List.of());

    private final List<String> ufs;

    private UfFilter(List<String> ufs) {
        this.ufs = List.copyOf(ufs);
    }

    public static UfFilter none() {
        return NONE;
    }

    /** " mg " -> "MG"; null -> "". */
    public static String normalize(String raw) {
        return raw == null ? "" : raw.strip().toUpperCase(Locale.ROOT);
    }

    /**
     * Normalized, checked, duplicates dropped, sorted. Null or empty = no filter.
     *
     * @throws Invalid a value that is not one of the 27 acronyms (a blank one included)
     */
    public static UfFilter of(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return NONE;
        }
        List<String> invalid = new ArrayList<>();
        TreeSet<String> canonical = new TreeSet<>();
        for (String value : raw) {
            String normalized = normalize(value);
            if (VALID.contains(normalized)) {
                canonical.add(normalized);
            } else if (invalid.size() < VALID.size()) {
                invalid.add(value == null ? "" : value.strip());
            }
        }
        if (!invalid.isEmpty()) {
            throw new Invalid(invalid);
        }
        return new UfFilter(List.copyOf(canonical));
    }

    public boolean isEmpty() {
        return ufs.isEmpty();
    }

    /** The canonical list (alphabetical, no duplicate). */
    public List<String> values() {
        return ufs;
    }

    /** FR-UF-02: the UF is in the filter; an empty filter matches everything, a blank UF matches no filled one. */
    public boolean matches(String uf) {
        if (ufs.isEmpty()) {
            return true;
        }
        return ufs.contains(normalize(uf));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof UfFilter filter && ufs.equals(filter.ufs);
    }

    @Override
    public int hashCode() {
        return Objects.hash(ufs);
    }

    @Override
    public String toString() {
        return "UfFilter" + ufs;
    }

    /** At least one value is not a UF; {@link #invalidValues()} are as they came (stripped, null as ""). */
    public static final class Invalid extends RuntimeException {

        private final List<String> invalidValues;

        Invalid(List<String> invalidValues) {
            super("INVALID", null, false, false);
            this.invalidValues = List.copyOf(invalidValues);
        }

        public List<String> invalidValues() {
            return invalidValues;
        }
    }
}
