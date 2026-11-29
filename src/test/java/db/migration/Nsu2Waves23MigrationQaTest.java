package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA, NSU fase 2 ondas 2 e 3: V91_8..V91_13 over a database in the production shape (everything up to the migration
 * before V91_8, the CS Hub capture_stream with a cursor, SIEG keys in plain text, two firms with the SAME key).
 * Fictitious data; own scratch database; only with DB_HOST=localhost.
 */
@IntegrationTest
class Nsu2Waves23MigrationQaTest {

    private static final String SCRATCH = "taxify_qa_migr_n23";
    private static final String SAME_KEY = "chave-ficticia-0001-abcdef";
    private String port;
    private String user;
    private String password;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void create() {
        port = System.getenv().getOrDefault("DB_PORT", "3306");
        user = System.getenv().getOrDefault("DB_USER", "root");
        password = System.getenv().getOrDefault("DB_PASSWORD", "root");
        JdbcTemplate admin = jdbc("");
        admin.execute("DROP DATABASE IF EXISTS " + SCRATCH);
        admin.execute("CREATE DATABASE " + SCRATCH + " CHARACTER SET latin1");
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);
    }

    @AfterEach
    void drop() {
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
        jdbc("").execute("DROP DATABASE IF EXISTS " + SCRATCH);
    }

    private String url(String db) {
        return "jdbc:mysql://localhost:" + port + "/" + db
                + "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true";
    }

    private JdbcTemplate jdbc(String db) {
        return new JdbcTemplate(new DriverManagerDataSource(url(db), user, password));
    }

    private Flyway flyway(String target) {
        return Flyway.configure().dataSource(url(SCRATCH), user, password).locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("0").target(target).load();
    }

    private String beforeV91_8() {
        MigrationVersion mine = MigrationVersion.fromVersion("91.8");
        return Arrays.stream(Flyway.configure().dataSource(url(SCRATCH), user, password).locations("classpath:db/migration")
                        .load().info().all()).map(MigrationInfo::getVersion)
                .filter(v -> v != null && v.compareTo(mine) < 0).max(MigrationVersion::compareTo).orElseThrow().getVersion();
    }

    private static String cols(JdbcTemplate j, String table) {
        return j.queryForList("SELECT column_name, is_nullable, column_type, column_default FROM information_schema.columns"
                + " WHERE table_schema = DATABASE() AND table_name = ? ORDER BY ordinal_position", table).toString();
    }

    @Test
    void v91_8To13OverProductionShapeKeepsDataAndDoesNotFailOnTheSameKey() {
        flyway(beforeV91_8()).migrate();
        JdbcTemplate j = jdbc(SCRATCH);
        for (String f : List.of("cshub", "f2", "f3")) {
            j.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, NOW(), 'qa', ?)",
                    f, "Escritorio " + f);
        }
        j.update("INSERT INTO firm_integrations (id, accounting_firm_id, type, api_key, deleted, created_date, created_by)"
                + " VALUES ('i1', 'cshub', 'SIEG', ?, 0, NOW(), 'qa'), ('i2', 'f2', 'SIEG', ?, 0, NOW(), 'qa'),"
                + " ('i3', 'f3', 'SIEG', 'chave-ficticia-0003-zzzzzz', 0, NOW(), 'qa'),"
                + " ('i4', 'cshub', 'ACESSORIAS', ?, 0, NOW(), 'qa')", SAME_KEY, SAME_KEY, SAME_KEY);
        j.update("INSERT INTO firm_capture_providers (id, accounting_firm_id, provider_key, retrieval_mode, document_type, side,"
                + " priority, enabled, valid_from, parallel_until, version, deleted, created_by, created_date)"
                + " VALUES ('p1', 'cshub', 'SIEG', 'NSU', '*', '*', 0, 1, '2026-11-20', '2026-12-29', 0, 0, 'qa', NOW())");
        j.update("INSERT INTO capture_stream (id, scope_type, scope_id, provider_key, retrieval_mode, document_type, side,"
                + " cursor_value, provider_first_cursor, provider_last_cursor, last_success_at, created_by, created_date)"
                + " VALUES ('s1', 'FIRM', 'cshub', 'SIEG', 'NSU', '*', '*', 1200000, 563888, 1214885, NOW(6), 'qa', NOW(6))");
        List<Map<String, Object>> streamBefore = j.queryForList("SELECT * FROM capture_stream");
        List<Map<String, Object>> integBefore = j.queryForList("SELECT * FROM firm_integrations ORDER BY id");
        List<Map<String, Object>> providerBefore = j.queryForList("SELECT * FROM firm_capture_providers");

        var result = flyway("91.13").migrate();

        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(6);
        for (var pair : List.of(Map.entry("capture_stream", streamBefore), Map.entry("firm_capture_providers", providerBefore))) {
            List<Map<String, Object>> after = j.queryForList("SELECT * FROM " + pair.getKey());
            for (String c : pair.getValue().get(0).keySet()) {
                assertThat(after.get(0).get(c)).as(pair.getKey() + "." + c).isEqualTo(pair.getValue().get(0).get(c));
            }
        }
        List<Map<String, Object>> integAfter = j.queryForList("SELECT * FROM firm_integrations ORDER BY id");
        for (int i = 0; i < integBefore.size(); i++) {
            for (String c : integBefore.get(i).keySet()) {
                assertThat(integAfter.get(i).get(c)).as("firm_integrations." + c).isEqualTo(integBefore.get(i).get(c));
            }
            assertThat(integAfter.get(i).get("api_key_fingerprint")).isNull();
            assertThat(integAfter.get(i).get("api_key_validation")).isNull();
            assertThat(integAfter.get(i).get("provider_documents")).isNull();
        }
        assertThat(cols(j, "capture_stream")).contains("COLUMN_NAME=credential_fingerprint, IS_NULLABLE=YES, COLUMN_TYPE=char(64), COLUMN_DEFAULT=null")
                .contains("COLUMN_NAME=credential_changed_at, IS_NULLABLE=YES, COLUMN_TYPE=datetime(6), COLUMN_DEFAULT=null").contains("COLUMN_NAME=first_load_waiting_at, IS_NULLABLE=YES, COLUMN_TYPE=datetime(6), COLUMN_DEFAULT=null")
                .contains("COLUMN_NAME=last_up_to_date_at, IS_NULLABLE=YES");
        assertThat(cols(j, "firm_integrations")).contains("COLUMN_NAME=api_key_fingerprint, IS_NULLABLE=YES, COLUMN_TYPE=varchar(64), COLUMN_DEFAULT=null");
        assertThat(j.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"
                + " AND table_name = 'capture_read_failures'", Integer.class)).isEqualTo(1);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM capture_read_failures", Integer.class)).isZero();
        assertThat(j.queryForObject("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()"
                + " AND index_name = 'uk_firm_integration_fingerprint'", Integer.class)).isZero();
        List<String> messages = logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anyMatch(m -> m.contains("duplicates=1"));
        assertThat(messages).noneMatch(m -> m.contains("chave-ficticia"));
        assertThat(j.queryForMap("SELECT retrieval_mode m, parallel_until u FROM firm_capture_providers").toString())
                .contains("m=NSU").contains("2026-12-29");
        assertThat(j.queryForObject("SELECT cursor_value FROM capture_stream", Long.class)).isEqualTo(1200000L);
        var again = flyway("91.13").migrate();
        assertThat(again.migrationsExecuted).isZero();
        assertThat(flyway("91.13").validateWithResult().validationSuccessful).isTrue();
        assertThat(j.queryForObject("SELECT COUNT(*) FROM firm_integrations", Integer.class)).isEqualTo(4);
    }
}
