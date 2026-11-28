package br.com.cshub.taxify.domain.reform.simulation;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One validity period of a cClassTrib inside the year, for the 400 {@code date.required} (CA-RN-04, field
 * {@code periods}): its dates, its CST and its two reductions.
 */
public record ClassCodePeriod(LocalDate validFrom, LocalDate validTo, String cst, BigDecimal ibsReduction,
                              BigDecimal cbsReduction) {

    static ClassCodePeriod of(ClassCodeRow row) {
        return new ClassCodePeriod(row.validFrom(), row.validTo(), row.cst(), row.ibsReduction(), row.cbsReduction());
    }
}
