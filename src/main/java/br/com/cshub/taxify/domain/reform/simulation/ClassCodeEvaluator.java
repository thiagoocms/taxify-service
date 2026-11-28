package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.enumerated.ClassCodeSituation;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * CA-RN-04 (spec 2026-11-28), pure: which row of the official cClassTrib table a simulation uses.
 * <ul>
 *   <li>no code: {@code NOT_INFORMED}; no table activated: {@code NO_TABLE}; code in no version: {@code UNKNOWN};</li>
 *   <li>with the operation date {@code D}: the row with {@code validFrom <= D <= validTo} (the most recent start when two
 *       overlap), else {@code NOT_IN_FORCE};</li>
 *   <li>without the date: the code must be in force on <b>every</b> day of the year with the same reductions (P-CA-11);
 *       in force on no day: {@code NOT_IN_FORCE}; only on part of the year or with different reductions:
 *       {@link ClassCodeEvaluation#requiresDate()} with the periods of the year.</li>
 * </ul>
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
        Optional<ClassCodeRow> row = lookup.rows().stream().filter(r -> r.inForceOn(date)).max(BY_START);
        return row.map(r -> inForce(classCode, lookup, r))
                .orElseGet(() -> situation(ClassCodeSituation.NOT_IN_FORCE, classCode, lookup));
    }

    private static ClassCodeEvaluation wholeYear(String classCode, ClassCodeLookup lookup, int year) {
        LocalDate first = LocalDate.of(year, 1, 1);
        LocalDate last = LocalDate.of(year, 12, 31);
        List<ClassCodeRow> ofYear = lookup.rows().stream().filter(r -> r.overlaps(first, last)).sorted(BY_START).toList();
        if (ofYear.isEmpty()) {
            return situation(ClassCodeSituation.NOT_IN_FORCE, classCode, lookup);
        }
        boolean sameReductions = ofYear.stream().allMatch(r -> r.sameReductionsAs(ofYear.getFirst()));
        if (sameReductions && coversEveryDay(ofYear, first, last)) {
            return inForce(classCode, lookup, ofYear.getFirst());
        }
        return new ClassCodeEvaluation(null, classCode, null, lookup.sourceTable(), lookup.activeTable(),
                ofYear.stream().map(ClassCodePeriod::of).toList());
    }

    /** The rows (sorted by start) leave no day of {@code [first, last]} uncovered. */
    private static boolean coversEveryDay(List<ClassCodeRow> rows, LocalDate first, LocalDate last) {
        LocalDate nextUncovered = first;
        for (ClassCodeRow row : rows) {
            if (row.validFrom().isAfter(nextUncovered)) {
                return false;
            }
            if (row.validTo() == null) {
                return true;
            }
            if (!row.validTo().isBefore(nextUncovered)) {
                nextUncovered = row.validTo().plusDays(1);
            }
        }
        return nextUncovered.isAfter(last);
    }

    private static ClassCodeEvaluation inForce(String classCode, ClassCodeLookup lookup, ClassCodeRow row) {
        return new ClassCodeEvaluation(ClassCodeSituation.IN_FORCE, classCode, row, lookup.sourceTable(),
                lookup.activeTable(), null);
    }

    private static ClassCodeEvaluation situation(ClassCodeSituation situation, String classCode, ClassCodeLookup lookup) {
        return new ClassCodeEvaluation(situation, classCode, null, lookup.sourceTable(), lookup.activeTable(), null);
    }
}
