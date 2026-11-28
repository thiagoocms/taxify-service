package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.enumerated.ClassCodeSituation;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * CA-RN-04 (spec 2026-11-28), pure: which row of the official cClassTrib table a simulation uses.
 * <ul>
 *   <li>no code: {@code NOT_INFORMED}; no table activated: {@code NO_TABLE}; code in no version: {@code UNKNOWN};</li>
 *   <li>with the operation date {@code D}: the row with {@code validFrom <= D <= validTo}, else {@code NOT_IN_FORCE};</li>
 *   <li>without the date: the code must be in force on <b>every</b> day of the year with the same CST and the same
 *       reductions (P-CA-11); in force on no day: {@code NOT_IN_FORCE}; only on part of the year, or with a CST or a
 *       reduction that changes along it: {@link ClassCodeEvaluation#requiresDate()} with the periods of the year.</li>
 * </ul>
 * Rows of one code never overlap: the F1a's import refuses overlapping validity periods, so two rows in force on the
 * same day are a broken catalog, not a fiscal case - {@link IllegalStateException} instead of choosing one.
 */
public final class ClassCodeEvaluator {

    private static final Comparator<ClassCodeRow> BY_START = Comparator.comparing(ClassCodeRow::validFrom);

    private ClassCodeEvaluator() {
    }

    public static ClassCodeEvaluation evaluate(String classCode, ClassCodeLookup lookup, int year, LocalDate operationDate) {
        if (classCode == null) {
            return new ClassCodeEvaluation(ClassCodeSituation.NOT_INFORMED, null, null, null, null, null);
        }
        if (!lookup.hasTable()) {
            return situation(ClassCodeSituation.NO_TABLE, classCode, lookup);
        }
        if (lookup.rows().isEmpty()) {
            return situation(ClassCodeSituation.UNKNOWN, classCode, lookup);
        }
        return operationDate != null ? onDate(classCode, lookup, operationDate) : wholeYear(classCode, lookup, year);
    }

    private static ClassCodeEvaluation onDate(String classCode, ClassCodeLookup lookup, LocalDate date) {
        List<ClassCodeRow> inForce = lookup.rows().stream().filter(r -> r.inForceOn(date)).toList();
        if (inForce.size() > 1) {
            throw overlapping(classCode);
        }
        return inForce.isEmpty() ? situation(ClassCodeSituation.NOT_IN_FORCE, classCode, lookup)
                : inForce(classCode, lookup, inForce.getFirst());
    }

    private static ClassCodeEvaluation wholeYear(String classCode, ClassCodeLookup lookup, int year) {
        LocalDate first = LocalDate.of(year, 1, 1);
        LocalDate last = LocalDate.of(year, 12, 31);
        List<ClassCodeRow> ofYear = lookup.rows().stream().filter(r -> r.overlaps(first, last)).sorted(BY_START).toList();
        if (ofYear.isEmpty()) {
            return situation(ClassCodeSituation.NOT_IN_FORCE, classCode, lookup);
        }
        boolean sameRule = ofYear.stream().allMatch(r -> r.sameRuleAs(ofYear.getFirst()));
        if (coversEveryDay(classCode, ofYear, first, last) && sameRule) {
            return inForce(classCode, lookup, ofYear.getFirst());
        }
        return new ClassCodeEvaluation(null, classCode, null, lookup.sourceTable(), lookup.activeTable(),
                ofYear.stream().map(ClassCodePeriod::of).toList());
    }

    /** The rows (sorted by start, never overlapping) leave no day of {@code [first, last]} uncovered. */
    private static boolean coversEveryDay(String classCode, List<ClassCodeRow> rows, LocalDate first, LocalDate last) {
        LocalDate nextUncovered = first;
        boolean covered = true;
        for (int i = 0; i < rows.size(); i++) {
            ClassCodeRow row = rows.get(i);
            if (i > 0 && overlaps(rows.get(i - 1), row)) {
                throw overlapping(classCode);
            }
            if (row.validFrom().isAfter(nextUncovered)) {
                covered = false;
            }
            nextUncovered = row.validTo() == null ? LocalDate.MAX : row.validTo().plusDays(1);
        }
        return covered && nextUncovered.isAfter(last);
    }

    private static boolean overlaps(ClassCodeRow earlier, ClassCodeRow later) {
        return earlier.validTo() == null || !earlier.validTo().isBefore(later.validFrom());
    }

    private static IllegalStateException overlapping(String classCode) {
        return new IllegalStateException("cClassTrib catalog with overlapping rows for " + classCode
                + " (the F1a import refuses overlapping validity periods)");
    }

    private static ClassCodeEvaluation inForce(String classCode, ClassCodeLookup lookup, ClassCodeRow row) {
        return new ClassCodeEvaluation(ClassCodeSituation.IN_FORCE, classCode, row, lookup.sourceTable(),
                lookup.activeTable(), null);
    }

    private static ClassCodeEvaluation situation(ClassCodeSituation situation, String classCode, ClassCodeLookup lookup) {
        return new ClassCodeEvaluation(situation, classCode, null, lookup.sourceTable(), lookup.activeTable(), null);
    }
}
