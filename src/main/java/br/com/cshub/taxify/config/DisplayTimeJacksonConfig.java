package br.com.cshub.taxify.config;

import br.com.cshub.taxify.common.time.DisplayTimeModule;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Registers the module that shows every moment of the API in Recife (UTC-3). */
@Configuration
public class DisplayTimeJacksonConfig {

    @Bean
    public DisplayTimeModule displayTimeModule() {
        return new DisplayTimeModule();
    }
}
