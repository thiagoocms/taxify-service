package br.com.cshub.taxify.domain.reform.simulation;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One operation to simulate, already checked and normalized (CA-RN-02): the year, the tax base the user informs
 * (value of the operation without IBS and CBS, P-CA-01; 2 places), the trimmed cClassTrib and NCM (each may be null,
 * not both) and the optional operation date inside the year.
 */
public record IbsCbsSimulationInput(int year, BigDecimal amount, String classCode, String ncm, LocalDate operationDate) {

    /** The date the NCM is checked on (CA-RN-06): the operation date, or 01/01 of the year without one. */
    public LocalDate referenceDate() {
        return operationDate != null ? operationDate : LocalDate.of(year, 1, 1);
    }
}
