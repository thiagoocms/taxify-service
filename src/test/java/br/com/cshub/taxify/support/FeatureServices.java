package br.com.cshub.taxify.support;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.FeatureFlagsProperties;
import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import br.com.cshub.taxify.config.StockSurveyProperties;
import br.com.cshub.taxify.service.feature.FeatureCatalog;
import br.com.cshub.taxify.service.feature.FeatureService;

import java.util.List;

import static org.mockito.Mockito.mock;

/**
 * A {@link FeatureService} for unit tests without Spring: the feature module off (the production default), so every
 * feature is its ceiling - the given properties - as before the module (spec 2026-11-29-rollout-funcionalidades-mvp,
 * ROM-RN-05). Nothing is read from a database.
 */
public final class FeatureServices {

    private FeatureServices() {
    }

    public static FeatureService ceilingsOnly(IbsCbsSimulationProperties simulation, StockSurveyProperties stock) {
        PlatformAdminService platformAdmin = new PlatformAdminService(List.of(), "", null);
        return new FeatureService(new FeatureFlagsProperties(), new FeatureCatalog(simulation, stock), null, null, platformAdmin);
    }
}
