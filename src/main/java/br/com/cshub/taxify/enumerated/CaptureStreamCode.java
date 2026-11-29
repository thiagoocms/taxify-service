package br.com.cshub.taxify.enumerated;

/**
 * The closed list of failure and warning codes of a cursor capture stream (NSU-RN-21), stored in
 * {@code capture_stream.failure_code}/{@code warning_code}. Chosen from the kind of error (HTTP status, envelope
 * flags, exception class) and never from the provider's text, which is neither stored nor shown (NSU-RN-20).
 */
public enum CaptureStreamCode {
    /** NSUs expired at the provider before they were read (cursor + 1 below the provider's first). */
    NSU_GAP,
    /** The cursor jumped to the start point of the reach (gap or cursor behind the month limit, NSU-RN-09). */
    NSU_REPOSITIONED,
    /** The start-point search found no NSU with a usable date (NSU-RN-22). */
    NSU_SEARCH_FAILED,
    /** An NSU that never came after the retries was skipped (NSU-RN-10). */
    NSU_SKIPPED,
    /** HTTP 429 or no slot left in the lane for the minute (NSU-RN-11). */
    RATE_LIMITED,
    /** HTTP 401/403. */
    PROVIDER_AUTH_FAILED,
    /** HTTP 5xx, timeout or connection failure. */
    PROVIDER_UNAVAILABLE,
    /** A ZIP that does not open, an envelope that does not parse or says it failed. */
    PROVIDER_BAD_RESPONSE,
    /** A batch could not be stored (database, storage, or a document that breaks the write) - done again on the next tick. */
    STORE_FAILED,
    /** The firm has no API key of the provider (FD-RN-44): no call is made. */
    CREDENTIAL_MISSING,
    /** The firm's API key changed with the stream on: the stream was reset and the first load runs again (N2-RN-17). */
    CREDENTIAL_CHANGED
}
