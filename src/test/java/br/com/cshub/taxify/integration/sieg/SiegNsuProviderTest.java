package br.com.cshub.taxify.integration.sieg;

import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.service.capture.nsu.CursorProviderException;
import br.com.cshub.taxify.support.NsuXmls;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** B-NSU-02: the ZIP of a batch read in memory and the closed list of codes (NSU-RN-21). Never calls the SIEG. */
class SiegNsuProviderTest {

    @Test
    void aBatchZipGivesOneXmlPerEntry() {
        byte[] zip = NsuXmls.zip(List.of(NsuXmls.nfe(NsuXmls.E1, NsuXmls.E2, "2026-11-10T10:00:00-03:00", 1),
                NsuXmls.cfe(), NsuXmls.nfe(NsuXmls.E1, null, "2026-11-10T10:00:00-03:00", 2)));
        assertThat(SiegNsuProvider.xmls(zip, true)).hasSize(3);
    }

    @Test
    void aJsonBodyIsNoDocumentAndABrokenZipFailsTheBatchOnly() {
        assertThat(SiegNsuProvider.xmls("{\"IsSuccess\":false}".getBytes(StandardCharsets.UTF_8), true)).isEmpty();
        byte[] broken = {'P', 'K', 3, 4, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26,
                27, 28, 29, 30};
        assertThatThrownBy(() -> SiegNsuProvider.xmls(broken, true)).isInstanceOf(CursorProviderException.class)
                .satisfies(e -> assertThat(((CursorProviderException) e).code()).isEqualTo(CaptureStreamCode.PROVIDER_BAD_RESPONSE));
        assertThat(SiegNsuProvider.xmls(broken, false)).isEmpty();
    }

    /** A SIEG of the test: answers the range and keeps the timeouts it was asked with. */
    static final class RangeOnlyClient implements SiegNsuFeignClient {
        Request.Options options;
        int status = 200;
        boolean timeout;

        @Override
        public Response range(String apiKey) {
            return answer();
        }

        @Override
        public Response range(String apiKey, Request.Options options) {
            this.options = options;
            if (timeout) {
                throw new RetryableException(-1, "Read timed out", Request.HttpMethod.GET, (Long) null, request());
            }
            return answer();
        }

        @Override
        public Response single(String apiKey, SingleRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Response batch(String apiKey, BatchRequest request) {
            throw new UnsupportedOperationException();
        }

        private static Request request() {
            return Request.create(Request.HttpMethod.GET, "http://sieg.exemplo.test/api/v1/consultar-nsu", Map.of(), null,
                    StandardCharsets.UTF_8, null);
        }

        private Response answer() {
            String body = "{\"IsSuccess\":true,\"IsFailure\":false,\"StatusCode\":200,\"Data\":{\"PrimeiroNsu\":563888,\"UltimoNsu\":1214885}}";
            return Response.builder().status(status).request(request()).headers(Map.of())
                    .body(body.getBytes(StandardCharsets.UTF_8)).build();
        }
    }

    @Test
    void theValidationRangeUsesItsOwnShortTimeoutAndATimeoutIsUnavailable() {
        RangeOnlyClient client = new RangeOnlyClient();
        SiegNsuProvider provider = new SiegNsuProvider(client, JsonMapper.builder().build());

        assertThat(provider.range("chave-ficticia-0001-abcdef", Duration.ofSeconds(10)).last()).isEqualTo(1_214_885L);
        assertThat(client.options.readTimeoutMillis()).isEqualTo(10_000);
        assertThat(client.options.connectTimeoutMillis()).isEqualTo(10_000);

        client.timeout = true;
        assertThatThrownBy(() -> provider.range("chave-ficticia-0001-abcdef", Duration.ofSeconds(10)))
                .isInstanceOfSatisfying(CursorProviderException.class,
                        e -> assertThat(e.code()).isEqualTo(CaptureStreamCode.PROVIDER_UNAVAILABLE));
        client.timeout = false;
        client.status = 401;
        assertThatThrownBy(() -> provider.range("chave-ficticia-0001-abcdef", Duration.ofSeconds(10)))
                .isInstanceOfSatisfying(CursorProviderException.class,
                        e -> assertThat(e.code()).isEqualTo(CaptureStreamCode.PROVIDER_AUTH_FAILED));
    }

    @Test
    void theStatusIsClassifiedByTheClosedList() {
        assertThat(SiegNsuProvider.classify(401)).isEqualTo(CaptureStreamCode.PROVIDER_AUTH_FAILED);
        assertThat(SiegNsuProvider.classify(403)).isEqualTo(CaptureStreamCode.PROVIDER_AUTH_FAILED);
        assertThat(SiegNsuProvider.classify(429)).isEqualTo(CaptureStreamCode.RATE_LIMITED);
        assertThat(SiegNsuProvider.classify(503)).isEqualTo(CaptureStreamCode.PROVIDER_UNAVAILABLE);
        assertThat(SiegNsuProvider.classify(400)).isEqualTo(CaptureStreamCode.PROVIDER_BAD_RESPONSE);
        assertThat(SiegNsuProvider.classify(null)).isEqualTo(CaptureStreamCode.PROVIDER_BAD_RESPONSE);
    }

    @Test
    void theCredentialSlotNeverCarriesTheKey() {
        String scope = SiegFeignClientConfig.scopeOf("chave-ficticia-de-teste");
        assertThat(scope).hasSize(33).startsWith("k").doesNotContain("chave");
        assertThat(SiegFeignClientConfig.scopeOf("chave-ficticia-de-teste")).isEqualTo(scope);
        assertThat(SiegFeignClientConfig.scopeOf("outra-chave")).isNotEqualTo(scope);
    }
}
