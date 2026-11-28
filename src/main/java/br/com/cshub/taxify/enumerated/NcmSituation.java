package br.com.cshub.taxify.enumerated;

/**
 * The NCM of a simulation (spec 2026-11-28, CA-RN-06): not informed, not checked (no NCM table in the Taxify), unknown,
 * not in force on the date, in force. Never changes the calculation - only a warning.
 */
public enum NcmSituation {
    NOT_INFORMED, NOT_CHECKED, UNKNOWN, NOT_IN_FORCE, IN_FORCE
}
