package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V90_7 (N2-RN-03) over rows that already exist: the database goes up to V90_6, gets four firms' rows in the old shape
 * and only then V90_7 runs. NSU direct (no {@code parallel_until}) and a parallel already ended become {@code DIRECT}
 * approvals; a parallel in progress - like the CS Hub's, target 29/12/2026 - and a row off stay without approval, so the
 * CS Hub keeps the PARALLEL mode after its target date. Own scratch database (taxify_qa_migr_n2), only with
 * DB_HOST=localhost.
 */
@IntegrationTest
class ParallelExitMigrationOnExistingDataTest {

    private static final String SCRATCH = "taxify_qa_migr_n2";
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

    private static void row(JdbcTemplate jdbc, String firm, String mode, boolean enabled, LocalDate validFrom, LocalDate until) {
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, NOW(), 'qa', ?)",
                firm, "Escritorio " + firm);
        jdbc.update("INSERT INTO firm_capture_providers (id, accounting_firm_id, provider_key, retrieval_mode, document_type, side,"
                + " priority, enabled, valid_from, parallel_until, version, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'SIEG', ?, '*', '*', 0, ?, ?, ?, 0, 0, 'qa', NOW())", "p-" + firm, firm, mode, enabled, validFrom, until);
    }

    private static Map<String, Object> exit(JdbcTemplate jdbc, String firm) {
        return jdbc.queryForMap("SELECT parallel_exit_approved_at AS at, parallel_exit_kind AS kind, parallel_exit_approved_by AS by_,"
                + " parallel_streak_from AS streak FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
    }

    @Test
    void v90_7MigratesTheExistingRowsByTheirState() {
        flyway("90.6").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        // a deploy on 05/01/2027, after the CS Hub's target date: the cutoff is fixed (29/11/2026), not the deploy day
        LocalDate validFrom = LocalDate.of(2026, 10, 1);
        row(jdbc, "direct", "NSU", true, validFrom, null);
        row(jdbc, "ended", "NSU", true, validFrom, LocalDate.of(2026, 11, 20));
        row(jdbc, "cshub", "NSU", true, LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 29));
        row(jdbc, "endedafterthecutoff", "NSU", true, validFrom, LocalDate.of(2026, 12, 28));
        row(jdbc, "targetonthecutoff", "NSU", true, validFrom, LocalDate.of(2026, 11, 29));
        row(jdbc, "off", "PERIOD", false, validFrom, null);

        flyway("90.7").migrate();

        Map<String, Object> direct = exit(jdbc, "direct");
        assertThat(direct.get("kind")).isEqualTo("DIRECT");
        assertThat(direct.get("by_")).isEqualTo("migration:V90_7");
        assertThat(direct.get("at")).as("valid_from 00:00 Recife in UTC")
                .isEqualTo(LocalDateTime.of(validFrom, LocalTime.of(3, 0)));

        Map<String, Object> ended = exit(jdbc, "ended");
        assertThat(ended.get("kind")).isEqualTo("DIRECT");
        assertThat(ended.get("at")).as("the day after the end, 00:00 Recife")
                .isEqualTo(LocalDateTime.of(LocalDate.of(2026, 11, 21), LocalTime.of(3, 0)));

        for (String inParallel : new String[]{"cshub", "endedafterthecutoff", "targetonthecutoff", "off"}) {
            Map<String, Object> row = exit(jdbc, inParallel);
            assertThat(row.get("at")).as(inParallel).isNull();
            assertThat(row.get("kind")).as(inParallel).isNull();
            assertThat(row.get("streak")).as(inParallel).isNull();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_capture_providers", Integer.class)).isEqualTo(6);
        assertThat(flyway("90.7").validateWithResult().validationSuccessful).isTrue();
    }
}
