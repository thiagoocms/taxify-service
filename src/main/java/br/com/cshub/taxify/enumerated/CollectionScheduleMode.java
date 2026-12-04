package br.com.cshub.taxify.enumerated;

/** PES-RN-27: catch-up (a round every 10 min while a day before today is PENDING) or normal (main + smaller rounds). */
public enum CollectionScheduleMode {
    CATCH_UP, NORMAL
}
