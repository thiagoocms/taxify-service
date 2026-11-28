package br.com.cshub.taxify.integration.sieg;

import feign.RequestInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;

/**
 * Configuration of {@link SiegNsuFeignClient} only (not a {@code @Configuration}: wired by the client's own child
 * context, like {@link SiegFeignClientConfig}). Adds the integrator's JWT; no in-memory limiter - the NSU lanes are
 * limited per API key in the database before each call (NSU-RN-11).
 */
public class SiegNsuFeignClientConfig {

    @Bean
    public RequestInterceptor siegNsuRequestInterceptor(SiegTokenService tokenService) {
        return template -> {
            if (tokenService.isConfigured()) {
                template.header(HttpHeaders.AUTHORIZATION, "Bearer ".concat(tokenService.getAccessToken()));
            }
        };
    }
}
