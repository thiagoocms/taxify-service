package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V91_18 to V91_19 (spec 2026-11-29-rollout-funcionalidades-mvp, B-ROM-01, CT-26) over a database that already had
 * data: taken to V91_17, a firm written by the old version, then the feature catalog migrations. Checks the four new
 * tables, the seed of section 5.1 (stages, "exige Tony", the SEEDED events by {@code system}, {@code revision = 1}), the
 * keys, that the old data stays untouched and that running the seed again duplicates nothing nor changes a row.
 *
 * <p>Uses its own scratch database ({@code taxify_qa_rom}) of the local MySQL, created and dropped by the test; only with
 * {@code DB_HOST=localhost}. Never touches the application's database.
 */
@IntegrationTest
class FeatureFlagsMigrationsOnExistingDataTest {

    private static final String SCRATCH = "taxify_qa_rom";
    private String port;
    private String user;
    private String password;

    @BeforeEach
    void createScratchDatabase() {
        port = System.getenv().getOrDefault("DB_PORT", "3306");
        user = System.getenv().getOrDefault("DB_USER", "root");
        password = System.getenv().getOrDefault("DB_PASSWORD", "root");
        JdbcTemplate admin = jdbc("");
        admin.execute("DROP DATABASE IF EXISTS " + SCRATCH);
        admin.execute("CREATE DATABASE " + SCRATCH + " CHARACTER SET latin1");
    }

    @AfterEach
    void dropScratchDatabase() {
        jdbc("").execute("DROP DATABASE IF EXISTS " + SCRATCH);
    }

    private String url(String database) {
        return "jdbc:mysql://localhost:" + port + "/" + database
                + "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true";
    }

    private JdbcTemplate jdbc(String database) {
        return new JdbcTemplate(new DriverManagerDataSource(url(database), user, password));
    }

    private Flyway flyway(String target) {
        return Flyway.configure().dataSource(url(SCRATCH), user, password).locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("0").target(target).load();
    }

    @Test
    void createsTheCatalogAndSeedsItOnceOverExistingData() {
        flyway("91.17").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ? AND table_name IN"
                + " ('feature_flags','feature_flag_firms','feature_flag_events','feature_flag_revision')", Integer.class, SCRATCH)).isZero();
        String firmId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Exemplo')",
                firmId, Timestamp.valueOf(LocalDateTime.of(2026, 11, 20, 9, 0)));

        flyway("latest").migrate();

        List<Map<String, Object>> flags = jdbc.queryForList("SELECT flag_key, application, stage, kill_switch, requires_owner,"
                + " version, created_by FROM feature_flags ORDER BY flag_key");
        assertThat(flags).extracting(row -> row.get("flag_key")).containsExactly("taxify.capture.state-portal-collector",
                "taxify.capture.state-portal-import", "taxify.fiscal.month-closing-board", "taxify.invoices.manual-rectification", "taxify.menu.cte",
                "taxify.menu.nfce", "taxify.reform.ibs-cbs-calculator", "taxify.reform.stock-credit");
        assertThat(flags).extracting(row -> row.get("stage")).containsExactly("DEVELOPMENT", "DEVELOPMENT", "DEVELOPMENT", "DEVELOPMENT", "GENERAL", "GENERAL",
                "DEVELOPMENT", "DEVELOPMENT");
        assertThat(flags).extracting(row -> bool(row.get("requires_owner"))).containsExactly(true, true, true, true, false, false, true, true);
        assertThat(flags).allSatisfy(row -> {
            assertThat(bool(row.get("kill_switch"))).isFalse();
            assertThat(((Number) row.get("version")).longValue()).isZero();
            assertThat(row.get("application")).isEqualTo("taxify");
            assertThat(row.get("created_by")).isEqualTo("system");
        });
        List<Map<String, Object>> events = jdbc.queryForList("SELECT event_type, actor_login, actor_owner, actor_user_id,"
                + " before_value, after_value, reason FROM feature_flag_events");
        assertThat(events).hasSize(8).allSatisfy(event -> {
            assertThat(event.get("event_type")).isEqualTo("SEEDED");
            assertThat(event.get("actor_login")).isEqualTo("system");
            assertThat(bool(event.get("actor_owner"))).isFalse();
            assertThat(event.get("actor_user_id")).isNull();
            assertThat(event.get("before_value")).isNull();
            assertThat((String) event.get("after_value")).startsWith("{\"stage\":");
            assertThat((String) event.get("reason")).hasSizeBetween(10, 500);
        });
        // V91_19 seeds the revision at 1; V91_31, V91_77 and V91_102 (new rows in the catalog) move it once each
        assertThat(jdbc.queryForObject("SELECT revision FROM feature_flag_revision WHERE id = 1", Long.class)).isEqualTo(4L);
        assertThat(jdbc.queryForObject("SELECT name FROM accounting_firms WHERE id = ?", String.class, firmId))
                .isEqualTo("Escritorio Exemplo");

        // CT-26: the seed again (and over a row changed meanwhile) duplicates nothing and changes no row
        jdbc.update("UPDATE feature_flags SET stage = 'PILOT', version = 3 WHERE flag_key = 'taxify.reform.ibs-cbs-calculator'");
        jdbc.update("UPDATE feature_flag_revision SET revision = 9 WHERE id = 1");
        V91_19__FeatureFlagSeed.seed(jdbc, LocalDateTime.of(2026, 12, 1, 9, 0));
        V91_19__FeatureFlagSeed.seed(jdbc, LocalDateTime.of(2026, 12, 1, 9, 0));
        db.migration.V91_31__MonthClosingFeatureSeed.seed(jdbc, LocalDateTime.of(2026, 12, 1, 9, 0));
        db.migration.V91_77__StatePortalFeatureSeed.seed(jdbc, LocalDateTime.of(2026, 12, 1, 9, 0));
        db.migration.V91_102__ManualRectificationFeatureSeed.seed(jdbc, LocalDateTime.of(2026, 12, 1, 9, 0));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_flags", Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_flag_events", Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_flag_revision", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT stage FROM feature_flags WHERE flag_key = 'taxify.reform.ibs-cbs-calculator'",
                String.class)).isEqualTo("PILOT");
        assertThat(jdbc.queryForObject("SELECT revision FROM feature_flag_revision WHERE id = 1", Long.class)).isEqualTo(9L);

        // the keys: one row per key, one firm once per feature, the firm and the feature must exist
        assertThatThrownBy(() -> jdbc.update("INSERT INTO feature_flags (id, application, flag_key, name, description, stage,"
                + " created_by, created_date) VALUES (?, 'taxify', 'taxify.menu.cte', 'x', 'x', 'GENERAL', 'qa', NOW())",
                UUID.randomUUID().toString())).isInstanceOf(DataIntegrityViolationException.class);
        String flagId = jdbc.queryForObject("SELECT id FROM feature_flags WHERE flag_key = 'taxify.menu.cte'", String.class);
        jdbc.update("INSERT INTO feature_flag_firms (id, feature_flag_id, accounting_firm_id, created_by, created_date)"
                + " VALUES (?, ?, ?, 'qa', NOW())", UUID.randomUUID().toString(), flagId, firmId);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO feature_flag_firms (id, feature_flag_id, accounting_firm_id, created_by,"
                + " created_date) VALUES (?, ?, ?, 'qa', NOW())", UUID.randomUUID().toString(), flagId, firmId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO feature_flag_firms (id, feature_flag_id, accounting_firm_id, created_by,"
                + " created_date) VALUES (?, ?, ?, 'qa', NOW())", UUID.randomUUID().toString(), flagId, UUID.randomUUID().toString()))
                .isInstanceOf(DataIntegrityViolationException.class);

        flyway("latest").validate();
    }

    private static boolean bool(Object value) {
        return value instanceof Boolean b ? b : ((Number) value).intValue() != 0;
    }
}
