package br.com.cshub.taxify.dto.reform;

import java.math.BigDecimal;

/**
 * Body of {@code POST /reform/ibs-cbs-simulations} (spec 2026-11-28, section 5). {@code operationDate} as text
 * ({@code AAAA-MM-DD}) so an invalid date answers the simulation's own 400 (CA-RN-02), not the generic one.
 */
public record IbsCbsSimulationRequestDTO(Integer year, BigDecimal amount, String classCode, String ncm,
                                         String operationDate) {
}
