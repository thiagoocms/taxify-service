package br.com.cshub.taxify.service.integration;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.config.IntegrationKeyProperties;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.capture.nsu.NsuRange;
import br.com.cshub.taxify.enumerated.ApiKeyValidation;
import br.com.cshub.taxify.enumerated.CaptureLane;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.service.capture.ProviderRateLimiter;
import br.com.cshub.taxify.service.capture.nsu.CursorCaptureProvider;
import br.com.cshub.taxify.service.capture.nsu.CursorProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

/**
 * N2-RN-16a: asks the SIEG ({@code consultar-nsu}) whether a SIEG key being saved works - one call, outside any
 * transaction, at most {@code TAXIFY_INTEGRATION_KEY_VALIDATION_TIMEOUT_SECONDS} (10 s), in the firm's
 * {@code NSU_RANGE} lane. {@code VALID} with the account's documents (last - first NSU + 1); 401/403 =
 * {@code INVALID}; anything else (5xx, timeout, 429, no slot, a bad answer) = {@code UNVERIFIED}. The SIEG's text is
 * never read, kept or logged; the log has the firm id and the result only.
 */
@Component
public class SiegKeyValidator {

    private static final Logger log = LoggerFactory.getLogger(SiegKeyValidator.class);

    /** What the SIEG said: {@code providerDocuments} only with {@code VALID}. */
    public record Check(ApiKeyValidation validation, Long providerDocuments) {

        public static Check unverified() {
            return new Check(ApiKeyValidation.UNVERIFIED, null);
        }
    }

    private final CursorCaptureProvider provider;
    private final ProviderRateLimiter rateLimiter;
    private final SiegNsuProperties nsuProperties;
    private final IntegrationKeyProperties properties;

    public SiegKeyValidator(CursorCaptureProvider provider, ProviderRateLimiter rateLimiter, SiegNsuProperties nsuProperties,
                            IntegrationKeyProperties properties) {
        this.provider = provider;
        this.rateLimiter = rateLimiter;
        this.nsuProperties = nsuProperties;
        this.properties = properties;
    }

    /** {@code TAXIFY_INTEGRATION_KEY_VALIDATION_ENABLED}. */
    public boolean enabled() {
        return properties.isValidationEnabled();
    }

    public Check check(UUID firmId, String plainKey) {
        Check check = ask(firmId, plainKey);
        log.info("integration.key.validation firmId={} result={}", firmId, check.validation());
        return check;
    }

    private Check ask(UUID firmId, String plainKey) {
        try {
            if (!rateLimiter.tryAcquire(provider.providerKey(), CaptureLane.NSU_RANGE, firmId.toString(),
                    nsuProperties.getRangePerMinute())) {
                return Check.unverified();
            }
            NsuRange range = provider.range(plainKey, Duration.ofSeconds(Math.max(1, properties.getValidationTimeoutSeconds())));
            return new Check(ApiKeyValidation.VALID, documents(range));
        } catch (CursorProviderException e) {
            return e.code() == CaptureStreamCode.PROVIDER_AUTH_FAILED ? new Check(ApiKeyValidation.INVALID, null) : Check.unverified();
        } catch (RuntimeException e) {
            log.warn("integration.key.validation.failed firmId={} error={}", firmId, SqlErrors.describe(e));
            return Check.unverified();
        }
    }

    /** The documents of the account in the SIEG's window (NSUs are sequential per account): last - first + 1. */
    static Long documents(NsuRange range) {
        return range.last() < range.first() ? 0L : range.last() - range.first() + 1;
    }
}
