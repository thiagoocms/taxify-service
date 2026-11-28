package br.com.cshub.taxify.enumerated;

/**
 * Situation of an official table (spec 2026-11-27, F1a, TO-RN-08): the active version up to date, stale (more than
 * {@code TAXIFY_OFFICIAL_TABLE_STALE_DAYS} without an update) or no version activated.
 */
public enum OfficialTableSituation {
    OK, STALE, NO_TABLE
}
