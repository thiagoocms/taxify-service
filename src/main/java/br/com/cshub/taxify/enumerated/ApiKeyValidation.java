package br.com.cshub.taxify.enumerated;

/**
 * N2-RN-16a: what the provider said of an integration's API key the last time it was asked. {@code VALID}: it answered
 * with the key; {@code INVALID}: it refused the key (HTTP 401/403, also seen by the NSU cycle, N2-RN-18 c);
 * {@code UNVERIFIED}: it could not be asked (down, timeout, no slot) - the key was kept.
 */
public enum ApiKeyValidation {
    VALID, INVALID, UNVERIFIED
}
