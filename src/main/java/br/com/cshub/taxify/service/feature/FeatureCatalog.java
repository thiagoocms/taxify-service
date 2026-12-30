package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import br.com.cshub.taxify.config.ManualRectificationProperties;
import br.com.cshub.taxify.config.MonthClosingProperties;
import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.config.StockSurveyProperties;
import br.com.cshub.taxify.domain.feature.FeatureDefinition;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The features the code declares (ROM-RN-01, section 5.1 of the spec): the source of the fail values, the ceilings and
 * "exige Tony". A key here without a row in the database is evaluated by its fail value; a row without a definition
 * here is shown in the console as "sem uso no código" and always evaluated off.
 */
@Component
public class FeatureCatalog {

    public static final String CEILING_CALCULATOR = "TAXIFY_IBSCBS_SIMULATION_ENABLED";
    public static final String CEILING_STOCK_CREDIT = "TAXIFY_STOCK_SURVEY_ENABLED";
    public static final String CEILING_MONTH_CLOSING = "TAXIFY_MONTH_CLOSING_ENABLED";
    public static final String CEILING_STATE_PORTAL_IMPORT = "TAXIFY_STATE_PORTAL_IMPORT_ENABLED";
    public static final String CEILING_STATE_PORTAL_COLLECTOR = "TAXIFY_STATE_PORTAL_COLLECTOR_ENABLED";
    public static final String CEILING_MANUAL_RECTIFICATION = "TAXIFY_MANUAL_RECTIFICATION_ENABLED";

    private final Map<String, FeatureDefinition> definitions = new LinkedHashMap<>();

    /** Without the month closing ceiling (it stays off): the tests of the other features. */
    public FeatureCatalog(IbsCbsSimulationProperties simulationProperties, StockSurveyProperties stockSurveyProperties) {
        this(simulationProperties, stockSurveyProperties, new MonthClosingProperties());
    }

    /** Without the state portal ceilings (they stay off): the tests of the other features. */
    public FeatureCatalog(IbsCbsSimulationProperties simulationProperties, StockSurveyProperties stockSurveyProperties,
                          MonthClosingProperties monthClosingProperties) {
        this(simulationProperties, stockSurveyProperties, monthClosingProperties, new StatePortalProperties());
    }

    /** Without the manual rectification ceiling (it stays off): the tests of the other features. */
    public FeatureCatalog(IbsCbsSimulationProperties simulationProperties, StockSurveyProperties stockSurveyProperties,
                          MonthClosingProperties monthClosingProperties, StatePortalProperties statePortalProperties) {
        this(simulationProperties, stockSurveyProperties, monthClosingProperties, statePortalProperties,
                new ManualRectificationProperties());
    }

    @Autowired
    public FeatureCatalog(IbsCbsSimulationProperties simulationProperties, StockSurveyProperties stockSurveyProperties,
                          MonthClosingProperties monthClosingProperties, StatePortalProperties statePortalProperties,
                          ManualRectificationProperties manualRectificationProperties) {
        this(List.of(
                new FeatureDefinition(FeatureKeys.IBS_CBS_CALCULATOR, FeatureKeys.TAXIFY, false, CEILING_CALCULATOR,
                        simulationProperties::isEnabled, true),
                new FeatureDefinition(FeatureKeys.STOCK_CREDIT, FeatureKeys.TAXIFY, false, CEILING_STOCK_CREDIT,
                        stockSurveyProperties::isEnabled, true),
                new FeatureDefinition(FeatureKeys.MONTH_CLOSING_BOARD, FeatureKeys.TAXIFY, false, CEILING_MONTH_CLOSING,
                        monthClosingProperties::isEnabled, true),
                new FeatureDefinition(FeatureKeys.STATE_PORTAL_IMPORT, FeatureKeys.TAXIFY, false, CEILING_STATE_PORTAL_IMPORT,
                        statePortalProperties::isImportEnabled, true),
                new FeatureDefinition(FeatureKeys.STATE_PORTAL_COLLECTOR, FeatureKeys.TAXIFY, false,
                        CEILING_STATE_PORTAL_COLLECTOR,
                        () -> statePortalProperties.isImportEnabled() && statePortalProperties.getCollector().isEnabled(), true),
                new FeatureDefinition(FeatureKeys.MANUAL_RECTIFICATION, FeatureKeys.TAXIFY, false, CEILING_MANUAL_RECTIFICATION,
                        manualRectificationProperties::isEnabled, true),
                FeatureDefinition.withoutCeiling(FeatureKeys.MENU_NFCE, FeatureKeys.TAXIFY, true, false),
                FeatureDefinition.withoutCeiling(FeatureKeys.MENU_CTE, FeatureKeys.TAXIFY, true, false)));
    }

    public FeatureCatalog(List<FeatureDefinition> definitions) {
        for (FeatureDefinition definition : definitions) {
            if (this.definitions.put(definition.key(), definition) != null) {
                throw new IllegalArgumentException("duplicate feature key: " + definition.key());
            }
        }
    }

    public Optional<FeatureDefinition> find(String key) {
        return Optional.ofNullable(key == null ? null : definitions.get(key));
    }

    /** Every definition of one application, in key order. */
    public List<FeatureDefinition> of(String application) {
        return definitions.values().stream()
                .filter(definition -> definition.application().equals(application))
                .sorted((a, b) -> a.key().compareTo(b.key()))
                .toList();
    }

    public List<FeatureDefinition> all() {
        return List.copyOf(definitions.values());
    }

    public Set<String> applications() {
        Set<String> applications = new TreeSet<>();
        definitions.values().forEach(definition -> applications.add(definition.application()));
        return applications;
    }

    public boolean isKnownApplication(String application) {
        return application != null && applications().contains(application);
    }
}
