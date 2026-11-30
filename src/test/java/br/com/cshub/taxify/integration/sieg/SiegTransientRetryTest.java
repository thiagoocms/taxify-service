package br.com.cshub.taxify.integration.sieg;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.exception.SiegIntegrationException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlPackageExtractor;
import feign.FeignException;
import feign.Request;
import feign.RequestTemplate;
import feign.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 429 / 502-504 of SIEG retried in the same call, with Retry-After or the doubling backoff, through the limiter. */
@ExtendWith(MockitoExtension.class)
class SiegTransientRetryTest {

    private static final String API_KEY = "test-api-key";
    private static final Instant NOW = Instant.parse("2026-11-30T05:10:00Z");

    @Mock
    private SiegFeignClient feignClient;
    @Mock
    private MessageService messageService;

    private final List<Duration> waits = new ArrayList<>();
    private SiegRateLimiter limiter;
    private SiegClient client;

    @BeforeEach
    void setUp() {
        lenient().when(messageService.getMessage(any())).thenReturn("error");
        SiegProperties properties = new SiegProperties();
        limiter = new SiegRateLimiter(properties);
        client = new SiegClient(feignClient, new FiscalXmlPackageExtractor(), messageService, retry(2, 30, 120));
    }

    private SiegTransientRetry retry(int retries, int base, int max) {
        SiegProperties.TransientRetry settings = new SiegProperties.TransientRetry();
        settings.setMaxRetries(retries);
        settings.setBaseDelaySeconds(base);
        settings.setMaxDelaySeconds(max);
        return new SiegTransientRetry(settings, limiter, Clock.fixed(NOW, ZoneOffset.UTC), waits::add);
    }

    @Test
    void a429IsRetriedAndTheCallSucceeds() {
        when(feignClient.downloadXmls(any(), any())).thenReturn(response(429, Map.of()), response(429, Map.of()),
                response(200, Map.of(), "<nfeProc/>"));

        assertThat(client.downloadXmls(sampleRequest(), API_KEY)).hasSize(1);
        assertThat(waits).containsExactly(Duration.ofSeconds(30), Duration.ofSeconds(60));
        // the wait holds the instance's other SIEG calls too
        assertThat(limiter.pausedForMillis()).isPositive();
    }

    @Test
    void retryAfterInSecondsIsRespectedAndCapped() {
        when(feignClient.downloadXmls(any(), any())).thenReturn(response(429, Map.of("Retry-After", List.of("45"))),
                response(503, Map.of("retry-after", List.of("600"))), response(200, Map.of(), "<nfeProc/>"));

        client.downloadXmls(sampleRequest(), API_KEY);

        assertThat(waits).containsExactly(Duration.ofSeconds(45), Duration.ofSeconds(120));
    }

    @Test
    void retryAfterAsAnHttpDate() {
        SiegTransientRetry retry = retry(2, 30, 120);
        assertThat(retry.retryAfter(Map.of("Retry-After", List.of("Mon, 30 Nov 2026 05:11:15 GMT")))).isEqualTo(Duration.ofSeconds(75));
        assertThat(retry.retryAfter(Map.of("Retry-After", List.of("garbage")))).isNull();
    }

    @Test
    void afterTheLastRetryTheStatusIsKept() {
        when(feignClient.downloadXmls(any(), any())).thenReturn(response(429, Map.of()));

        assertThatThrownBy(() -> client.downloadXmls(sampleRequest(), API_KEY))
                .isInstanceOfSatisfying(SiegIntegrationException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(429));
        verify(feignClient, times(3)).downloadXmls(any(), any());
    }

    @Test
    void aPermanentStatusIsNeverRetried() {
        when(feignClient.downloadXmls(any(), any())).thenReturn(response(401, Map.of()));

        assertThatThrownBy(() -> client.downloadXmls(sampleRequest(), API_KEY)).isInstanceOf(SiegIntegrationException.class);
        verify(feignClient, times(1)).downloadXmls(any(), any());
        assertThat(waits).isEmpty();
    }

    @Test
    void theCountIsRetriedOnA504() {
        Request request = Request.create(Request.HttpMethod.POST, "/api/v1/contar-xmls", Map.of(), null, new RequestTemplate());
        when(feignClient.countXmls(any(), any()))
                .thenThrow(new FeignException.GatewayTimeout("timeout", request, new byte[0], Map.of()))
                .thenReturn(new SiegCountXmlsResponse(true, null, 200, null, false));

        // a success without data is still invalid, but it shows the second attempt went out
        assertThatThrownBy(() -> client.countXmls(sampleRequest(), API_KEY))
                .isInstanceOfSatisfying(SiegIntegrationException.class, e -> assertThat(e.getHttpStatus()).isNull());
        verify(feignClient, times(2)).countXmls(any(), any());
        assertThat(waits).containsExactly(Duration.ofSeconds(30));
    }

    @Test
    void zeroRetriesIsTheOldBehavior() {
        client = new SiegClient(feignClient, new FiscalXmlPackageExtractor(), messageService, retry(0, 30, 120));
        when(feignClient.downloadXmls(any(), any())).thenReturn(response(429, Map.of()));

        assertThatThrownBy(() -> client.downloadXmls(sampleRequest(), API_KEY)).isInstanceOf(SiegIntegrationException.class);
        verify(feignClient, times(1)).downloadXmls(any(), any());
    }

    /** Never a wait while the caller holds a transaction (row locks, a pooled connection): fails as before. */
    @Test
    void insideATransactionTheStatusIsKeptWithoutWaiting() {
        when(feignClient.downloadXmls(any(), any())).thenReturn(response(429, Map.of()));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> client.downloadXmls(sampleRequest(), API_KEY)).isInstanceOf(SiegIntegrationException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verify(feignClient, times(1)).downloadXmls(any(), any());
        assertThat(waits).isEmpty();
    }

    private static Response response(int status, Map<String, Collection<String>> headers) {
        return response(status, headers, "{}");
    }

    private static Response response(int status, Map<String, Collection<String>> headers, String body) {
        Request request = Request.create(Request.HttpMethod.POST, "/api/v1/baixar-xmls", Map.of(), null, new RequestTemplate());
        return Response.builder().status(status).request(request).headers(headers)
                .body(body.getBytes(StandardCharsets.UTF_8)).build();
    }

    private static SiegDownloadXmlsRequest sampleRequest() {
        return new SiegDownloadXmlsRequest(1, 50, 0, null, null, "12345678000199", null, true);
    }
}
