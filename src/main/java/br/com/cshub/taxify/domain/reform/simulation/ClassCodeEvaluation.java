package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.enumerated.ClassCodeSituation;

import java.util.List;

/**
 * The cClassTrib of a simulation after the date (CA-RN-04): its {@link ClassCodeSituation situation}, the row in force
 * ({@code row}, only with {@code IN_FORCE}), the version the rows came from and the active one (for the stale warning).
 * {@link #requiresDate()} when, without an operation date, the code is in force only part of the year or with different
 * reductions along it - then {@code situation} is null and {@code periods} lists the rows of the year (400).
 */
public record ClassCodeEvaluation(ClassCodeSituation situation, String classCode, ClassCodeRow row,
                                  ClassTableVersion sourceTable, ClassTableVersion activeTable,
                                  List<ClassCodePeriod> periods) {

    public ClassCodeEvaluation {
        periods = periods == null ? List.of() : List.copyOf(periods);
    }

    public boolean requiresDate() {
        return !periods.isEmpty();
    }

    /** The version cited by the answer: the one the rows came from, or the active one when the code is unknown. */
    public ClassTableVersion citedTable() {
        return sourceTable != null ? sourceTable : activeTable;
    }
}
