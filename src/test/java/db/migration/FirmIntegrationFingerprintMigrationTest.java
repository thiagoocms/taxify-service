package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;

import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V91_12 (N2-RN-15, 16; CT-N2-11) over rows that already exist: the database goes up to the migration before it, gets
 * the keys in text and only then V91_12 runs. Without repeated keys the unique key on the fingerprint is created; with
 * the same key in two firms it is not (logged with the count only) and the deploy goes on. Fictitious keys; own scratch
 * database (taxify_qa_migr_n2k), only with DB_HOST=localhost.
 */
@IntegrationTest
class FirmIntegrationFingerprintMigrationTest {

    private static final String SCRATCH = "taxify_qa_migr_n2k";
    private static final String BEFORE = "91.11";
    private static final String TARGET = "91.12";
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
        if (BEFORE.equals(target)) {
            target = before();
        }
        return Flyway.configure().dataSource(url(SCRATCH), user, password).locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("0").target(target).load();
    }

    /** The last migration before V91_12, whatever its number (the numbering of the earlier waves may move). */
    private String before() {
        MigrationVersion mine = MigrationVersion.fromVersion(TARGET);
        return Arrays.stream(Flyway.configure().dataSource(url(SCRATCH), user, password).locations("classpath:db/migration")
                        .load().info().all())
                .map(MigrationInfo::getVersion)
                .filter(version -> version != null && version.compareTo(mine) < 0)
                .max(MigrationVersion::compareTo).orElseThrow().getVersion();
    }

    private static void key(JdbcTemplate jdbc, String firm, String type, String apiKey) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM accounting_firms WHERE id = ?", Integer.class, firm) == 0) {
            jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, NOW(), 'qa', ?)",
                    firm, "Escritorio " + firm);
        }
        jdbc.update("INSERT INTO firm_integrations (id, accounting_firm_id, type, api_key, deleted, created_date, created_by)"
                + " VALUES (?, ?, ?, ?, 0, NOW(), 'qa')", type + "-" + firm, firm, type, apiKey);
    }

    private static int uniqueKeys(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()"
                + " AND table_name = 'firm_integrations' AND index_name = 'uk_firm_integration_fingerprint'", Integer.class);
    }

    @Test
    void withoutRepeatedKeysTheUniqueKeyIsCreatedAndTheKeysStayAsTheyWere() {
        flyway(BEFORE).migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        key(jdbc, "f1", "SIEG", "chave-ficticia-0001-abcdef");
        key(jdbc, "f2", "SIEG", "chave-ficticia-0002-123456");
        key(jdbc, "f1", "ACESSORIAS", "chave-ficticia-0001-abcdef"); // the same text in another integration type is fine

        flyway(TARGET).migrate();

        assertThat(uniqueKeys(jdbc)).isPositive();
        assertThat(jdbc.queryForObject("SELECT api_key FROM firm_integrations WHERE id = 'SIEG-f1'", String.class))
                .isEqualTo("chave-ficticia-0001-abcdef");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_integrations WHERE api_key_fingerprint IS NULL"
                + " AND api_key_validation IS NULL AND provider_documents IS NULL", Integer.class)).isEqualTo(3);
        assertThat(flyway(TARGET).validateWithResult().validationSuccessful).isTrue();
    }

    @Test
    void theSameKeyInTwoFirmsLeavesTheUniqueKeyOutAndTheDeployGoesOn() {
        flyway(BEFORE).migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        key(jdbc, "f1", "SIEG", "chave-ficticia-0001-abcdef");
        key(jdbc, "f2", "SIEG", " chave-ficticia-0001-abcdef ");

        flyway(TARGET).migrate();

        assertThat(uniqueKeys(jdbc)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_integrations", Integer.class)).isEqualTo(2);
        assertThat(flyway(TARGET).validateWithResult().validationSuccessful).isTrue();
    }
}
