package br.com.cshub.taxify.integration.sieg;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.exception.SiegIntegrationException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlPackageExtractor;
import feign.FeignException;
import feign.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Component
public class SiegClient {

    private static final Logger log = LoggerFactory.getLogger(SiegClient.class);
    private static final int MAX_ERROR_BODY_CHARS = 500;

    private final SiegFeignClient feignClient;
    private final FiscalXmlPackageExtractor packageExtractor;
    private final MessageService messageService;
    /** 429 / 502-504 retried in the same call ({@link SiegTransientRetry}); none in the clients built without Spring. */
    private final SiegTransientRetry transientRetry;

    public SiegClient(SiegFeignClient feignClient, FiscalXmlPackageExtractor packageExtractor,
                       MessageService messageService) {
        this(feignClient, packageExtractor, messageService, SiegTransientRetry.none());
    }

    @Autowired
    public SiegClient(SiegFeignClient feignClient, FiscalXmlPackageExtractor packageExtractor,
                      MessageService messageService, SiegTransientRetry transientRetry) {
        this.feignClient = feignClient;
        this.packageExtractor = packageExtractor;
        this.messageService = messageService;
        this.transientRetry = transientRetry;
    }

    /**
     * How many documents match this filter, per SIEG's own count (not the size of a downloaded batch) - checked before
     * calling {@link #downloadXmls} so a company with nothing pending doesn't spend a rate-limited download call for nothing.
     * SIEG answers every type at once (NFe/NFCe/CTe/CFe/NFSe) whatever the request's TipoXml: the NF-e and NFS-e counts
     * are kept ({@link SiegDocumentCounts}), so the NFS-e check reuses the NF-e side's count without a request of its own.
     *
     * @param apiKey the calling AccountingFirm's own SIEG "X-API-Key" (FirmIntegration of type SIEG)
     */
    public SiegDocumentCounts countXmls(SiegDownloadXmlsRequest request, String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new SiegIntegrationException("error.sieg.api.key.missing", messageService.getMessage("error.sieg.api.key.missing"));
        }

        for (int retries = 0; ; retries++) {
            try {
                SiegCountXmlsResponse response = feignClient.countXmls(apiKey, request);
                if (response == null || !response.isSuccess() || response.data() == null) {
                    throw new SiegIntegrationException("error.sieg.integration.failed", messageService.getMessage("error.sieg.integration.failed"));
                }
                return SiegDocumentCounts.of(response.data());
            } catch (FeignException e) {
                if (e.status() >= 400) {
                    if (retried("contar-xmls", e.status(), retries, e.responseHeaders())) {
                        continue;
                    }
                    // the status only: the exception's message carries the response body (P-CP-09)
                    log.warn("SIEG contar-xmls returned HTTP {} (error.sieg.integration.failed)", e.status());
                    throw new SiegIntegrationException("error.sieg.integration.failed", messageService.getMessage("error.sieg.integration.failed"),
                            e.status());
                }
                throw new SiegIntegrationException("error.sieg.integration.failed", messageService.getMessage("error.sieg.integration.failed"), e);
            }
        }
    }

    /**
     * A transient answer (429, 502-504) with retries left, outside any transaction: waits the backoff - holding the instance's other SIEG calls
     * too - and says to call again. Only the endpoint, the status and the wait reach the log.
     */
    private boolean retried(String endpoint, int status, int retriesDone, Map<String, Collection<String>> headers) {
        if (!transientRetry.shouldRetry(status, retriesDone)) {
            return false;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            // never a wait while holding row locks and a pooled connection: the caller's next turn tries again
            log.info("SIEG {} returned HTTP {} inside a transaction - not retried here", endpoint, status);
            return false;
        }
        Duration delay = transientRetry.delay(retriesDone, headers);
        log.info("SIEG {} returned HTTP {} - retry {} in {} s", endpoint, status, retriesDone + 1, delay.toSeconds());
        return transientRetry.await(delay);
    }

    /**
     * @param apiKey the calling AccountingFirm's own SIEG "X-API-Key" (FirmIntegration of type SIEG)
     */
    public List<byte[]> downloadXmls(SiegDownloadXmlsRequest request, String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new SiegIntegrationException("error.sieg.api.key.missing", messageService.getMessage("error.sieg.api.key.missing"));
        }

        for (int retries = 0; ; retries++) {
            try (Response response = feignClient.downloadXmls(apiKey, request)) {
                byte[] body = readBody(response);
                if (response.status() == 404 && errorSnippet(body).contains("Nenhum arquivo XML localizado")) {
                    // SIEG's way of saying "this page is empty" - not a failure
                    log.info("SIEG baixar-xmls: no XML for this request (skip {})", request.skip());
                    return List.of();
                }
                if (response.status() >= 400) {
                    if (retried("baixar-xmls", response.status(), retries, response.headers())) {
                        continue;
                    }
                    // P-CP-09: never the body - it can carry a CNPJ, a key or a token. Only the status and the code.
                    log.warn("SIEG baixar-xmls returned HTTP {} (error.sieg.integration.failed)", response.status());
                    throw new SiegIntegrationException("error.sieg.integration.failed", messageService.getMessage("error.sieg.integration.failed"),
                            response.status());
                }
                return packageExtractor.extract(body);
            } catch (FeignException e) {
                throw new SiegIntegrationException("error.sieg.integration.failed", messageService.getMessage("error.sieg.integration.failed"), e);
            }
        }
    }

    private byte[] readBody(Response response) {
        if (response.body() == null) {
            return new byte[0];
        }
        try (InputStream in = response.body().asInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new SiegIntegrationException("error.sieg.integration.failed", messageService.getMessage("error.sieg.integration.failed"), e);
        }
    }

    private String errorSnippet(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        return text.length() > MAX_ERROR_BODY_CHARS ? text.substring(0, MAX_ERROR_BODY_CHARS) : text;
    }
}
