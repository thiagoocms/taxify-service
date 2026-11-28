package br.com.cshub.taxify.enumerated;

/**
 * Why a simulation was {@code NOT_CALCULATED} (spec 2026-11-28, CA-RN-03 to CA-RN-05) - a closed list; the text of
 * each is {@code reform.simulation.reason.<NAME>} in messages_*.properties. Declared in the order they are reported.
 */
public enum IbsCbsSimulationReason {
    NO_RATE_FOR_YEAR, RATE_INCOMPLETE, CLASS_TABLE_MISSING, CLASS_CODE_UNKNOWN, CLASS_CODE_NOT_IN_FORCE,
    REDUCTION_MISSING, CST_NOT_SIMULATED
}
