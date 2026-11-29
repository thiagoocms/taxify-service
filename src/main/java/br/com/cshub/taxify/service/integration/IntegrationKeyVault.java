package br.com.cshub.taxify.service.integration;

import br.com.cshub.taxify.common.SecretCipher;
import br.com.cshub.taxify.config.IntegrationKeyProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * How an integration's API key is kept in {@code firm_integrations.api_key} (N2-RN-13, 15): {@code enc:v1:} + base64 of
 * the {@link SecretCipher} (AES-GCM, {@code CERT_ENCRYPTION_KEY}) while {@code TAXIFY_INTEGRATION_KEY_ENCRYPTION_ENABLED}
 * is on and the key is configured, else the text itself (today's behaviour). A value without the prefix is always read
 * as text, so both kinds live together. The fingerprint (HMAC-SHA256 under the same key, 64 hex) exists only while the
 * key is configured: without it nothing is fingerprinted (null) and the checks that use it fall back to the text.
 *
 * <p>The switch on without the key never stops the application (production must keep starting as it does today): it is
 * logged at startup ({@code integration.key.encryption.unavailable}) and the keys stay in text until the key is set.
 * Never logs a key or a fingerprint.
 */
@Component
public class IntegrationKeyVault {

    public static final String PREFIX = "enc:v1:";

    private static final Logger log = LoggerFactory.getLogger(IntegrationKeyVault.class);

    /** A stored key that cannot be read back (encrypted with a key that is missing or changed). */
    public static class UnreadableKeyException extends RuntimeException {
        public UnreadableKeyException() {
            super("the stored API key cannot be decrypted (CERT_ENCRYPTION_KEY missing or changed)");
        }
    }

    private final SecretCipher cipher;
    private final IntegrationKeyProperties properties;

    public IntegrationKeyVault(SecretCipher cipher, IntegrationKeyProperties properties) {
        this.cipher = cipher;
        this.properties = properties;
        if (properties.isEncryptionEnabled() && !cipher.isConfigured()) {
            log.error("integration.key.encryption.unavailable - TAXIFY_INTEGRATION_KEY_ENCRYPTION_ENABLED=true without"
                    + " CERT_ENCRYPTION_KEY: the API keys stay in plain text until the key is set");
        } else if (!cipher.isConfigured()) {
            log.info("integration.key.fingerprint.disabled - no CERT_ENCRYPTION_KEY: keys in plain text, no fingerprint");
        }
    }

    /** New keys are written encrypted (never on the way back, {@code TAXIFY_INTEGRATION_KEY_DECRYPT_ON_STARTUP}). */
    public boolean encryptionActive() {
        return properties.isEncryptionEnabled() && cipher.isConfigured() && !properties.isDecryptOnStartup();
    }

    /** Fingerprints can be made (the key is configured). */
    public boolean fingerprintAvailable() {
        return cipher.isConfigured();
    }

    /** The value to store for a plain key (already stripped): encrypted when {@link #encryptionActive()}. */
    public String seal(String plain) {
        if (plain == null) {
            return null;
        }
        return encryptionActive() ? PREFIX + cipher.encryptText(plain) : plain;
    }

    public static boolean isSealed(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }

    /**
     * The plain key of a stored value (null for none).
     *
     * @throws UnreadableKeyException an encrypted value without the key, or with another key
     */
    public String open(String stored) {
        if (!StringUtils.hasText(stored)) {
            return null;
        }
        if (!isSealed(stored)) {
            return stored;
        }
        if (!cipher.isConfigured()) {
            throw new UnreadableKeyException();
        }
        try {
            return cipher.decryptText(stored.substring(PREFIX.length()));
        } catch (RuntimeException e) {
            throw new UnreadableKeyException();
        }
    }

    /** N2-RN-15: the fingerprint of a plain key (stripped), or null without the key configured. */
    public String fingerprint(String plain) {
        if (!StringUtils.hasText(plain) || !cipher.isConfigured()) {
            return null;
        }
        return cipher.mac(plain.strip());
    }
}
