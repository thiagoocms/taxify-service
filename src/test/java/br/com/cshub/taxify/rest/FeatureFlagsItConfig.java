package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.LocalDatabaseOnly;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import db.migration.V91_19__FeatureFlagSeed;
import db.migration.V91_31__MonthClosingFeatureSeed;
import db.migration.V91_77__StatePortalFeatureSeed;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;

/**
 * The one Spring context of the feature rollout integration tests (spec 2026-11-29-rollout-funcionalidades-mvp): the
 * Recife clock at a fixed instant, two platform admins (one of them the owner) and the platform firm. Every class of
 * the area uses the same annotations, so they share it.
 */
@TestConfiguration
public class FeatureFlagsItConfig {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-00000000c0de";
    static final String OWNER = "it.rom.owner";
    static final String ADMIN = "it.rom.admin";
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 9, 0);

    static final String PROPERTY_ADMINS = "taxify.platform.admin-logins=" + OWNER + "," + ADMIN;
    static final String PROPERTY_OWNERS = "taxify.platform.owner-logins=" + OWNER;
    static final String PROPERTY_FIRM = "taxify.platform.firm-id=" + PLATFORM_FIRM;

    @Bean
    @Primary
    MutableClock featureFlagsTestClock() {
        return new MutableClock(NOW);
    }

    /**
     * Puts the catalog back as the seed left it (V91_19): the stages, no kill switch, version 0, no firm, only the
     * SEEDED events, and moves the revision so every photo reloads. Only these tests change the catalog.
     */
    static void resetCatalog(JdbcTemplate jdbc) {
        LocalDatabaseOnly.requireLocal(jdbc);
        jdbc.update("DELETE FROM feature_flag_firms");
        jdbc.update("DELETE FROM feature_flag_events WHERE event_type <> 'SEEDED'");
        for (String key : jdbc.queryForList("SELECT flag_key FROM feature_flags", String.class)) {
            String stage = FeatureKeys.MONTH_CLOSING_BOARD.equals(key) || FeatureKeys.STATE_PORTAL_IMPORT.equals(key)
                    || FeatureKeys.STATE_PORTAL_COLLECTOR.equals(key)
                    || FeatureKeys.MANUAL_RECTIFICATION.equals(key) ? "DEVELOPMENT" : V91_19__FeatureFlagSeed.seedStage(key);
            if (stage == null) {
                jdbc.update("DELETE FROM feature_flag_events WHERE feature_flag_id = (SELECT id FROM feature_flags WHERE flag_key = ?)", key);
                jdbc.update("DELETE FROM feature_flags WHERE flag_key = ?", key);
            } else {
                jdbc.update("UPDATE feature_flags SET stage = ?, kill_switch = 0, version = 0, last_modified_by = NULL,"
                        + " last_modified_date = NULL WHERE flag_key = ?", stage, key);
            }
        }
        V91_19__FeatureFlagSeed.seed(jdbc, NOW);
        V91_31__MonthClosingFeatureSeed.seed(jdbc, NOW);
        V91_77__StatePortalFeatureSeed.seed(jdbc, NOW);
        db.migration.V91_102__ManualRectificationFeatureSeed.seed(jdbc, NOW);
        jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1 WHERE id = 1");
    }
}
