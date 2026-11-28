package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Calculadora de IBS/CBS (spec 2026-11-28), {@code taxify.reform.ibs-cbs-simulation.*} in application.yaml. Born off:
 * {@code POST /reform/ibs-cbs-simulations} answers 404 and {@code GET /reform/features} brings
 * {@code ibsCbsSimulation.enabled = false} (CA-RN-01) - switched on at the EC2 by Tony after the parallel run (V-CA-1).
 */
@Component
@ConfigurationProperties(prefix = "taxify.reform.ibs-cbs-simulation")
public class IbsCbsSimulationProperties {

    /** TAXIFY_IBSCBS_SIMULATION_ENABLED. */
    private boolean enabled = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
