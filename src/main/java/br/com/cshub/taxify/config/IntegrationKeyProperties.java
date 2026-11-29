package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * The API keys of the integrations in {@code firm_integrations} (spec NSU fase 2, N2-RN-13 to 16a),
 * {@code taxify.integration-key.*} in application.yaml. Both switches are born off.
 */
@Component
@ConfigurationProperties(prefix = "taxify.integration-key")
public class IntegrationKeyProperties {

    /** TAXIFY_INTEGRATION_KEY_ENCRYPTION_ENABLED: store the key encrypted ({@code enc:v1:}) with CERT_ENCRYPTION_KEY. */
    private boolean encryptionEnabled = false;
    /** TAXIFY_INTEGRATION_KEY_VALIDATION_ENABLED: saving the SIEG key asks the SIEG ({@code consultar-nsu}) whether it works. */
    private boolean validationEnabled = false;
    /** TAXIFY_INTEGRATION_KEY_VALIDATION_TIMEOUT_SECONDS: the most the save waits for the SIEG. */
    private int validationTimeoutSeconds = 10;
    /** TAXIFY_INTEGRATION_KEY_BACKFILL_CRON (Recife). */
    private String backfillCron = "0 20 4 * * *";
    /** TAXIFY_INTEGRATION_KEY_BACKFILL_ON_STARTUP: the backfill also runs when the application starts. */
    private boolean backfillOnStartup = true;
    /**
     * TAXIFY_INTEGRATION_KEY_DECRYPT_ON_STARTUP: the way back - with CERT_ENCRYPTION_KEY, the startup decrypts every
     * {@code enc:v1:} key back to text and nothing is encrypted while on (before rolling back to an older image).
     */
    private boolean decryptOnStartup = false;

    public boolean isDecryptOnStartup() {
        return decryptOnStartup;
    }

    public void setDecryptOnStartup(boolean decryptOnStartup) {
        this.decryptOnStartup = decryptOnStartup;
    }

    public boolean isBackfillOnStartup() {
        return backfillOnStartup;
    }

    public void setBackfillOnStartup(boolean backfillOnStartup) {
        this.backfillOnStartup = backfillOnStartup;
    }

    public boolean isEncryptionEnabled() {
        return encryptionEnabled;
    }

    public void setEncryptionEnabled(boolean encryptionEnabled) {
        this.encryptionEnabled = encryptionEnabled;
    }

    public boolean isValidationEnabled() {
        return validationEnabled;
    }

    public void setValidationEnabled(boolean validationEnabled) {
        this.validationEnabled = validationEnabled;
    }

    public int getValidationTimeoutSeconds() {
        return validationTimeoutSeconds;
    }

    public void setValidationTimeoutSeconds(int validationTimeoutSeconds) {
        this.validationTimeoutSeconds = validationTimeoutSeconds;
    }

    public String getBackfillCron() {
        return backfillCron;
    }

    public void setBackfillCron(String backfillCron) {
        this.backfillCron = backfillCron;
    }
}
