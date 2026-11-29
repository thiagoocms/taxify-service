package br.com.cshub.taxify.integration.sieg;

import com.fasterxml.jackson.annotation.JsonProperty;
import feign.Request;
import feign.Response;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;

/**
 * SIEG's NSU routes (spec captura SIEG por NSU, 0.1, confirmed in the real test of 2026-11-27): the range
 * ({@code GET consultar-nsu}, JSON), one NSU ({@code POST baixar-xml/nsu}, a ZIP with one XML) and up to 50 NSUs
 * ({@code POST baixar-xml/nsu/lote}, a ZIP with one XML per NSU found). Same JWT of the integrator as today plus the
 * firm's own {@code X-API-Key}. Its own client and configuration ({@link SiegNsuFeignClientConfig}): these limits are
 * per endpoint and API key, counted in the database by the capture core - not the in-memory 2 req/min of the period
 * mode.
 */
@FeignClient(name = "siegNsuClient", url = "${sieg.base-url}", configuration = SiegNsuFeignClientConfig.class)
public interface SiegNsuFeignClient {

    @GetMapping(path = "/api/v1/consultar-nsu", produces = MediaType.APPLICATION_JSON_VALUE)
    Response range(@RequestHeader("X-API-Key") String apiKey);

    /** The same range with its own connect and read timeouts (the validation of a key being saved, N2-RN-16a). */
    @GetMapping(path = "/api/v1/consultar-nsu", produces = MediaType.APPLICATION_JSON_VALUE)
    Response range(@RequestHeader("X-API-Key") String apiKey, Request.Options options);

    @PostMapping(path = "/api/v1/baixar-xml/nsu", produces = MediaType.APPLICATION_JSON_VALUE)
    Response single(@RequestHeader("X-API-Key") String apiKey, @RequestBody SingleRequest request);

    @PostMapping(path = "/api/v1/baixar-xml/nsu/lote", produces = MediaType.APPLICATION_JSON_VALUE)
    Response batch(@RequestHeader("X-API-Key") String apiKey, @RequestBody BatchRequest request);

    record SingleRequest(@JsonProperty("Nsu") long nsu) {
    }

    record BatchRequest(@JsonProperty("NumerosNsu") List<Long> numbers) {
    }

    /** {@code {IsSuccess, ErrorMessage, Code, StatusCode, Data: {PrimeiroNsu, UltimoNsu}, IsFailure}} - the message is never kept. */
    record RangeResponse(@JsonProperty("IsSuccess") boolean success,
                         @JsonProperty("IsFailure") boolean failure,
                         @JsonProperty("StatusCode") Integer statusCode,
                         @JsonProperty("Data") RangeData data) {
    }

    record RangeData(@JsonProperty("PrimeiroNsu") Long first, @JsonProperty("UltimoNsu") Long last) {
    }
}
