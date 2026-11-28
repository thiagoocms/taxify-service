package br.com.cshub.taxify.enumerated;

/**
 * The cClassTrib of a simulation against the official table (spec 2026-11-28, CA-RN-04; F1a TO-RN-07): not informed,
 * no table activated yet, unknown code, known but not in force on the date (or year), in force.
 */
public enum ClassCodeSituation {
    NOT_INFORMED, NO_TABLE, UNKNOWN, NOT_IN_FORCE, IN_FORCE
}
