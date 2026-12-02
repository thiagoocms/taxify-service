package br.com.cshub.taxify.service.certificate;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.CertificateImportProperties;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * CI-RN-06: at most {@value CertificateImportProperties#MAX_CONCURRENT_REQUESTS} check/import requests at once per
 * instance - each holds up to 2 MB of .pfx in memory. The next one is not queued: it gets 429
 * {@code error.certificate.import.busy} and the front tries again after {@code retryAfterSeconds}.
 */
@Component
public class CertificateImportGate {

    private final Semaphore permits;
    private final MessageService messageService;

    @Autowired
    public CertificateImportGate(MessageService messageService) {
        this(messageService, CertificateImportProperties.MAX_CONCURRENT_REQUESTS);
    }

    CertificateImportGate(MessageService messageService, int maxConcurrent) {
        this.permits = new Semaphore(maxConcurrent);
        this.messageService = messageService;
    }

    public <T> T run(Supplier<T> work) {
        if (!permits.tryAcquire()) {
            throw new TooManyRequestsException("error.certificate.import.busy", messageService.getMessage("error.certificate.import.busy"),
                    Map.of("retryAfterSeconds", CertificateImportProperties.RETRY_AFTER_SECONDS));
        }
        try {
            return work.get();
        } finally {
            permits.release();
        }
    }
}
