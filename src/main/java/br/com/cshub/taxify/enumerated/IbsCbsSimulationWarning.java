package br.com.cshub.taxify.enumerated;

/**
 * Warnings of a simulation (spec 2026-11-28, CA-RN-03, 04, 05, 06 and 09). Declared in the order of the contract
 * (section 5): the answer lists them sorted by this order. Text: {@code reform.simulation.warning.<NAME>}.
 */
public enum IbsCbsSimulationWarning {
    RATE_NOT_LAW, CLASS_TABLE_STALE, REDUCTION_IGNORED, NO_CLASS_CODE, NCM_UNKNOWN, NCM_NOT_IN_FORCE, TEST_YEAR,
    SIMULATION_ONLY
}
