package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.FeatureFlagsProperties;
import br.com.cshub.taxify.domain.feature.FeatureContext;
import br.com.cshub.taxify.domain.feature.FeatureDefinition;
import br.com.cshub.taxify.domain.feature.FeatureEvaluator;
import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Whether a feature is on (ROM-RN-05 to ROM-RN-10), in the OpenFeature shape: {@link #isEnabled(String, FeatureContext)}
 * takes the key and the context, so an OFREP route can come later without a rewrite.
 * <ul>
 *   <li>Module off ({@code TAXIFY_FEATURE_FLAGS_ENABLED=false}, the default): only the ceiling - the behaviour of before
 *       the module. No query, no context read.</li>
 *   <li>Module on: the instance's photo of the catalog ({@link FeatureFlagSnapshot}), never a query per evaluation.
 *       {@link #refresh()} reads only the revision and reloads the photo when it moved; a failed reload keeps the last
 *       good photo ({@code feature.flags.reload.failed}); without a photo every feature is {@code ceiling AND failValue}.
 *       </li>
 *   <li>An exception in the evaluation: {@code ceiling AND failValue} and {@code feature.evaluation.failed}.</li>
 *   <li>A key the code doesn't declare: off.</li>
 * </ul>
 * No log per evaluation (it would be one line per request).
 */
@Service
public class FeatureService {

    private static final Logger log = LoggerFactory.getLogger(FeatureService.class);

    private final FeatureFlagsProperties properties;
    private final FeatureCatalog catalog;
    private final FeatureSnapshotLoader loader;
    private final FeatureContextResolver contextResolver;
    private final FeatureEvaluator evaluator;
    private final AtomicReference<FeatureFlagSnapshot> snapshot = new AtomicReference<>();

    public FeatureService(FeatureFlagsProperties properties, FeatureCatalog catalog, FeatureSnapshotLoader loader,
                          FeatureContextResolver contextResolver, PlatformAdminService platformAdminService) {
        this.properties = properties;
        this.catalog = catalog;
        this.loader = loader;
        this.contextResolver = contextResolver;
        this.evaluator = new FeatureEvaluator(platformAdminService.platformFirmId().orElse(null));
    }

    public boolean moduleEnabled() {
        return properties.isEnabled();
    }

    public boolean isEnabled(String key, FeatureContext context) {
        return catalog.find(key).map(definition -> evaluate(definition, context)).orElse(false);
    }

    /** For the logged-in user (ROM-RN-06); with the module off the user is not even read. */
    public boolean isEnabledForCurrentUser(String key) {
        Optional<FeatureDefinition> definition = catalog.find(key);
        if (definition.isEmpty()) {
            return false;
        }
        if (!moduleEnabled()) {
            return evaluate(definition.get(), FeatureContext.anonymous());
        }
        return evaluate(definition.get(), contextResolver.current());
    }

    /** Every feature of the application, in key order (ROM-RN-12). */
    public Map<String, Boolean> evaluateAll(String application, FeatureContext context) {
        Map<String, Boolean> features = new LinkedHashMap<>();
        for (FeatureDefinition definition : catalog.of(application)) {
            features.put(definition.key(), evaluate(definition, context));
        }
        return features;
    }

    public FeatureContext currentContext() {
        return moduleEnabled() ? contextResolver.current() : FeatureContext.anonymous();
    }

    /** The revision of the photo in use; 0 without one or with the module off (the photo is not used then). */
    public long revision() {
        FeatureFlagSnapshot current = snapshot.get();
        return current == null || !moduleEnabled() ? 0L : current.revision();
    }

    private boolean evaluate(FeatureDefinition definition, FeatureContext context) {
        try {
            return evaluator.evaluate(definition, moduleEnabled(), snapshot.get(), context);
        } catch (RuntimeException e) {
            log.warn("feature.evaluation.failed key={} errorClass={}", definition.key(), e.getClass().getSimpleName());
            return FeatureEvaluator.safeValue(definition);
        }
    }

    // ------------------------------------------------------------------ the photo

    /**
     * Reads the revision and reloads the photo when it moved (or when there is none). Never throws: a failure keeps the
     * last good photo. Does nothing with the module off.
     *
     * @return whether a new photo is in use
     */
    public synchronized boolean refresh() {
        if (!moduleEnabled()) {
            return false;
        }
        FeatureFlagSnapshot current = snapshot.get();
        try {
            long revision = loader.revision();
            if (current != null && current.revision() == revision) {
                return false;
            }
            long started = System.nanoTime();
            FeatureFlagSnapshot loaded = loader.load(revision);
            snapshot.set(loaded);
            log.info("feature.flags.reloaded revision={} flags={} firms={} durationMs={}", loaded.revision(),
                    loaded.flags().size(), loaded.firmCount(), (System.nanoTime() - started) / 1_000_000);
            for (FeatureDefinition definition : catalog.all()) {
                if (loaded.find(definition.key()).isEmpty()) {
                    log.warn("feature.catalog.missing key={}", definition.key());
                }
            }
            return true;
        } catch (RuntimeException e) {
            log.warn("feature.flags.reload.failed revision={} errorClass={}", current == null ? null : current.revision(),
                    e.getClass().getSimpleName());
            return false;
        }
    }
}
