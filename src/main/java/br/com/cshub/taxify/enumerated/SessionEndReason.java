package br.com.cshub.taxify.enumerated;

/** Why the extension saw an e-Fisco session end (telemetry of the session duration, Tony 2026-12-03). */
public enum SessionEndReason {
    EXPIRED_LOGIN_PAGE, CAPTCHA_AGAIN, HTTP_ERROR, USER_STOPPED, BROWSER_CLOSED, QUOTA
}
