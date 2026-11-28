package br.com.cshub.taxify.integration.sieg;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.enumerated.CaptureLane;
import br.com.cshub.taxify.exception.SiegIntegrationException;
import br.com.cshub.taxify.service.capture.ProviderRateLimiter;
import br.com.cshub.taxify.service.capture.period.PeriodQueueProperties;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Collection;
import java.util.HexFormat;

/**
 * Per-client Feign configuration for {@link SiegFeignClient}.
 * Deliberately NOT annotated with {@code @Configuration}/{@code @Component}: it's
 * wired in via {@code @FeignClient(configuration = ...)} and instantiated in that
 * client's own child context, so it must not be picked up by the app's main
 * component scan (which would make it a default for every Feign client).
 *
 * <p>The limit: by default the in-memory 2 req/min of the instance ({@link SiegRateLimiter}). With
 * {@code TAXIFY_SIEG_PERIOD_CREDENTIAL_LIMITER_ENABLED=true} (NSU-RN-29), the database limiter per API key and endpoint
 * instead ({@code PERIOD_DOWNLOAD} for baixar-xmls, {@code PERIOD_COUNT} for contar-xmls), shared by the two
 * instances. The key of the slot is a short SHA-256 of the API key - never the key itself.
 */
public class SiegFeignClientConfig {

    private static final Logger log = LoggerFactory.getLogger(SiegFeignClientConfig.class);
    private static final String COUNT_PATH = "contar-xmls";
    private static final String API_KEY_HEADER = "X-API-Key";
    /** A limiter wait never holds a call for longer than this (the read timeout of the client is 180 s). */
    private static final long MAX_WAIT_SECONDS = 600;

    @Bean
    public RequestInterceptor siegRequestInterceptor(SiegTokenService tokenService, SiegRateLimiter rateLimiter,
                                                     SiegRequestMeter requestMeter, PeriodQueueProperties periodProperties,
                                                     ProviderRateLimiter providerRateLimiter, Clock clock,
                                                     MessageService messageService) {
        return template -> {
            String path = template.path();
            boolean count = path != null && path.contains(COUNT_PATH);
            if (periodProperties.isCredentialLimiter()) {
                acquireCredentialSlot(template, count, periodProperties, providerRateLimiter, clock, messageService);
            } else {
                rateLimiter.acquire();
            }
            // counted after the limiter's slot: one request really about to go out (A5)
            requestMeter.record(count);
            if (tokenService.isConfigured()) {
                template.header(HttpHeaders.AUTHORIZATION, "Bearer ".concat(tokenService.getAccessToken()));
                log.info("SIEG OAuth configured");
            } else {
                log.warn("SIEG OAuth not configured (clientId/clientSecret/url blank) - "
                        + "calling baixar-xmls with X-API-Key only, no Authorization header");
            }
        };
    }

    /** A slot of the credential's lane, waiting at most {@link #MAX_WAIT_SECONDS}; longer = the call is refused (429). */
    private static void acquireCredentialSlot(RequestTemplate template, boolean count, PeriodQueueProperties properties,
                                              ProviderRateLimiter limiter, Clock clock, MessageService messageService) {
        Collection<String> keys = template.headers().get(API_KEY_HEADER);
        String apiKey = keys == null || keys.isEmpty() ? "" : keys.iterator().next();
        CaptureLane lane = count ? CaptureLane.PERIOD_COUNT : CaptureLane.PERIOD_DOWNLOAD;
        int limit = count ? properties.getCountPerMinute() : properties.getDownloadPerMinute();
        if (!limiter.acquire("SIEG", lane, scopeOf(apiKey), limit, clock.instant().plusSeconds(MAX_WAIT_SECONDS))) {
            log.warn("capture.period.rate.wait.exceeded lane={}", lane);
            throw new SiegIntegrationException("error.sieg.integration.failed",
                    messageService.getMessage("error.sieg.integration.failed"), 429);
        }
    }

    /** "k" + the first 32 hex digits of the SHA-256 of the API key: one slot per credential, the key never stored. */
    static String scopeOf(String apiKey) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(apiKey.getBytes(StandardCharsets.UTF_8));
            return "k" + HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
