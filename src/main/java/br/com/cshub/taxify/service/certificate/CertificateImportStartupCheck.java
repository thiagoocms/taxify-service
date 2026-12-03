package br.com.cshub.taxify.service.certificate;

import br.com.cshub.taxify.common.SecretCipher;
import br.com.cshub.taxify.config.CertificateImportProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Once, at startup: warns when the bulk import is allowed to store certificates without encryption (temporary flag). */
@Component
public class CertificateImportStartupCheck {

    private static final Logger log = LoggerFactory.getLogger(CertificateImportStartupCheck.class);

    private final CertificateImportProperties properties;
    private final SecretCipher cipher;

    public CertificateImportStartupCheck(CertificateImportProperties properties, SecretCipher cipher) {
        this.properties = properties;
        this.cipher = cipher;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warnWhenStoringWithoutEncryption() {
        if (properties.isEnabled() && properties.isAllowWithoutEncryptionKey() && !cipher.isConfigured()) {
            log.warn("certificate.import.allow-without-encryption-key is ON and CERT_ENCRYPTION_KEY is not set: "
                    + "bulk-imported certificates and passwords are stored WITHOUT encryption (file .pfx, password plain:)");
        }
    }
}
