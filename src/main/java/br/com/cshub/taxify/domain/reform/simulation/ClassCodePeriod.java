package br.com.cshub.taxify.domain.reform.simulation;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One validity period of a cClassTrib inside the year, for the 400 {@code date.required} (CA-RN-04, field {@code periods}). */
public record ClassCodePeriod(LocalDate validFrom, LocalDate validTo, BigDecimal ibsReduction, BigDecimal cbsReduction) {

    static ClassCodePeriod of(ClassCodeRow row) {
        return new ClassCodePeriod(row.validFrom(), row.validTo(), row.ibsReduction(), row.cbsReduction());
    }
}
