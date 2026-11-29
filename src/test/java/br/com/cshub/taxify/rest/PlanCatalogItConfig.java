package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.firmaccess.MutableClock;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;

/**
 * The one Spring context of the Taxify plans and contracting integration tests (spec 2026-11-29): the Recife clock at
 * a fixed instant. Imported by every class of the area with the same properties, so they share the context.
 */
@TestConfiguration
public class PlanCatalogItConfig {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000cc001";
    static final String CSADMIN = "it.cc.csadmin";
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 10, 0);

    @Bean
    @Primary
    MutableClock planCatalogTestClock() {
        return new MutableClock(NOW);
    }

    /** Every row of the area's tables: only these tests write them (the catalog is global, not per firm). */
    static void cleanCatalog(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM platform_plan_events");
        jdbc.update("DELETE FROM platform_plan_version_modules");
        jdbc.update("DELETE FROM platform_plan_version_tiers");
        jdbc.update("DELETE FROM platform_plan_versions");
        jdbc.update("DELETE FROM platform_plan_firms");
        jdbc.update("DELETE FROM platform_plans");
    }
}
