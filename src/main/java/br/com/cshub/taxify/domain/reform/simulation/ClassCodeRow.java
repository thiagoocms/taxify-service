package br.com.cshub.taxify.domain.reform.simulation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * One line of the official cClassTrib table (F1a, {@code ibs_cbs_class_codes}) with its reductions ({@code pRedIBS} and
 * {@code pRedCBS}, in percent; null when the version did not bring them), columns declared by the F1a migration that
 * creates the table (P-CA-12 = b). {@code validTo} null =
 * no end (or the implicit end of TO-RN-07 already applied by the catalog).
 */
public record ClassCodeRow(String cst, String cstDescription, String classCode, String description, LocalDate validFrom,
                           LocalDate validTo, BigDecimal ibsReduction, BigDecimal cbsReduction) {

    /** In force on {@code date}: {@code validFrom <= date} and ({@code validTo} null or {@code date <= validTo}). */
    public boolean inForceOn(LocalDate date) {
        return !validFrom.isAfter(date) && (validTo == null || !date.isAfter(validTo));
    }

    /** In force on at least one day of {@code [from, to]}. */
    public boolean overlaps(LocalDate from, LocalDate to) {
        return !validFrom.isAfter(to) && (validTo == null || !validTo.isBefore(from));
    }

    /** The same two reductions, compared by number ({@code 60} = {@code 60.0000}); both null is the same. */
    public boolean sameReductionsAs(ClassCodeRow other) {
        return sameNumber(ibsReduction, other.ibsReduction) && sameNumber(cbsReduction, other.cbsReduction);
    }

    /** The same CST (trimmed) and the same reductions: the same rule for the whole period (CA-RN-04). */
    public boolean sameRuleAs(ClassCodeRow other) {
        return Objects.equals(trimmed(cst), trimmed(other.cst)) && sameReductionsAs(other);
    }

    /** Some reduction other than zero filled in. */
    public boolean hasReduction() {
        return (ibsReduction != null && ibsReduction.signum() != 0) || (cbsReduction != null && cbsReduction.signum() != 0);
    }

    private static String trimmed(String value) {
        return value == null ? null : value.trim();
    }

    private static boolean sameNumber(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
