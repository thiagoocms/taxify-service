package br.com.cshub.taxify.enumerated;

/** PES-RN-20 and 6.7: why a run of the collector ended (a closed list - never the portal's text). */
public enum CollectionStopReason {
    COMPLETED, LIMIT_REACHED, LOGGED_OUT, HTTP_ERROR, UNEXPECTED_PAGE, UNEXPECTED_DOWNLOAD, TAB_CLOSED, IMPORT_FAILED,
    STOPPED_BY_USER, CAPTCHA_ABANDONED
}
