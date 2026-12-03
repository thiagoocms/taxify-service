package br.com.cshub.taxify.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Bulk import of A1 certificates (spec 2026-12-02-importacao-certificados-a1-em-lote, CI-RN-01 and CI-RN-03),
 * {@code taxify.certificate-import.*} in application.yaml. Born off: with {@code enabled=false} every route but
 * {@code /settings} answers 404. The size limits of one file and of the body are fixed by the spec.
 */
@Component
@ConfigurationProperties(prefix = "taxify.certificate-import")
public class CertificateImportProperties {

    /** A .pfx of an A1 weighs from 3 to 10 KB: more than this is not a certificate (CI-RN-03). */
    public static final int MAX_FILE_BYTES = 50 * 1024;
    /** The body of one request (CI-RN-03). */
    public static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    /** What the front waits before trying again after a 429 (CI-RN-06). */
    public static final int RETRY_AFTER_SECONDS = 5;
    /** Simultaneous check/import requests per instance (CI-RN-06). */
    public static final int MAX_CONCURRENT_REQUESTS = 2;

    /** TAXIFY_CERTIFICATE_IMPORT_ENABLED. */
    private boolean enabled = false;
    /** TAXIFY_CERTIFICATE_IMPORT_MAX_FILES_PER_REQUEST. */
    private int maxFilesPerRequest = 25;
    /** TAXIFY_CERTIFICATE_IMPORT_MAX_FILES_PER_BATCH. */
    private int maxFilesPerBatch = 500;

    /**
     * TAXIFY_CERTIFICATE_IMPORT_ALLOW_WITHOUT_ENCRYPTION_KEY (temporary, decision of 02/12). With true and no
     * CERT_ENCRYPTION_KEY the import stores the certificate the way the single upload does without the key
     * (file ".pfx", password "plain:"). With the key set it always encrypts, whatever this says.
     */
    @Value("${taxify.certificate.import.allow-without-encryption-key:false}")
    private boolean allowWithoutEncryptionKey = false;

    public boolean isAllowWithoutEncryptionKey() {
        return allowWithoutEncryptionKey;
    }

    public void setAllowWithoutEncryptionKey(boolean allowWithoutEncryptionKey) {
        this.allowWithoutEncryptionKey = allowWithoutEncryptionKey;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxFilesPerRequest() {
        return maxFilesPerRequest;
    }

    public void setMaxFilesPerRequest(int maxFilesPerRequest) {
        this.maxFilesPerRequest = maxFilesPerRequest;
    }

    public int getMaxFilesPerBatch() {
        return maxFilesPerBatch;
    }

    public void setMaxFilesPerBatch(int maxFilesPerBatch) {
        this.maxFilesPerBatch = maxFilesPerBatch;
    }
}
