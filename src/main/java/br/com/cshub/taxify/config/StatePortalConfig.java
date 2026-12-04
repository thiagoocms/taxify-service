package br.com.cshub.taxify.config;

import br.com.cshub.taxify.domain.stateportal.PeAssistedProvider;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProvider;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/** Spec 2026-12-04 (PES-RN-01): the registry of the state providers, built from the provider beans. */
@Configuration
public class StatePortalConfig {

    @Bean
    public PeAssistedProvider peAssistedProvider() {
        return new PeAssistedProvider();
    }

    @Bean
    public StateOutboundProviderRegistry stateOutboundProviderRegistry(List<StateOutboundProvider> providers,
                                                                       StatePortalProperties properties) {
        return new StateOutboundProviderRegistry(providers, properties::enabledUfs);
    }
}
