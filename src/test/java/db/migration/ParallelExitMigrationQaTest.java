package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA of V90_7..V90_11 (Q-N2-01): production-shaped rows at V90_6 (CS Hub in the parallel until 29/12, an NSU direct, a
 * parallel ended before 29/11, a firm without a row, a firm off), the effective mode before (the old rule, by date) and
 * after (the approval) at 29/11 and at a deploy after 29/12, the streams' data kept and the new columns' defaults.
 */
@IntegrationTest
class ParallelExitMigrationQaTest {

    private static final String SCRATCH = "taxify_qa_migr_n2b";
    private String port;
    private String user;
    private String password;

    @BeforeEach
    void create() {
        port = System.getenv().getOrDefault("DB_PORT", "3306");
        user = System.getenv().getOrDefault("DB_USER", "root");
        password = System.getenv().getOrDefault("DB_PASSWORD", "root");
        JdbcTemplate admin = jdbc("");
        admin.execute("DROP DATABASE IF EXISTS " + SCRATCH);
        admin.execute("CREATE DATABASE " + SCRATCH + " CHARACTER SET latin1");
    }

    @AfterEach
    void drop() {
        jdbc("").execute("DROP DATABASE IF EXISTS " + SCRATCH);
    }

    private String url(String db) {
        return "jdbc:mysql://localhost:" + port + "/" + db + "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true";
    }

    private JdbcTemplate jdbc(String db) {
        return new JdbcTemplate(new DriverManagerDataSource(url(db), user, password));
    }

    private Flyway flyway(String target) {
        var cfg = Flyway.configure().dataSource(url(SCRATCH), user, password).locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("0");
        if (target != null) {
            cfg.target(target);
        }
        return cfg.load();
    }

    private static void row(JdbcTemplate j, String firm, String mode, boolean enabled, LocalDate from, LocalDate until) {
        j.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, NOW(), 'qa', ?)", firm, "Esc " + firm);
        j.update("INSERT INTO firm_capture_providers (id, accounting_firm_id, provider_key, retrieval_mode, document_type, side,"
                + " priority, enabled, valid_from, parallel_until, version, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'SIEG', ?, '*', '*', 0, ?, ?, ?, 0, 0, 'qa', NOW())", "p-" + firm, firm, mode, enabled, from, until);
    }

    /** The old rule (dc0c1b4 NsuModeService.modeOf): by the date. */
    private static String oldMode(Map<String, Object> r, LocalDate today) {
        if (r == null || !Boolean.TRUE.equals(r.get("enabled")) || !"NSU".equals(r.get("retrieval_mode"))) {
            return "PERIOD";
        }
        LocalDate until = r.get("parallel_until") == null ? null : ((java.sql.Date) r.get("parallel_until")).toLocalDate();
        return until != null && !until.isBefore(today) ? "PARALLEL" : "NSU";
    }

    /** The new rule: the approval decides. */
    private static String newMode(Map<String, Object> r) {
        if (r == null || !Boolean.TRUE.equals(r.get("enabled")) || !"NSU".equals(r.get("retrieval_mode"))) {
            return "PERIOD";
        }
        return r.get("parallel_exit_approved_at") != null ? "NSU" : "PARALLEL";
    }

    private Map<String, Object> read(JdbcTemplate j, String firm) {
        var l = j.queryForList("SELECT * FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        return l.isEmpty() ? null : l.get(0);
    }

    @Test
    void effectiveModeDoesNotChangeForAnyone() {
        flyway("90.6").migrate();
        JdbcTemplate j = jdbc(SCRATCH);
        LocalDate from = LocalDate.of(2026, 10, 1);
        row(j, "cshub", "NSU", true, LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 29));
        row(j, "direct", "NSU", true, from, null);
        row(j, "expired", "NSU", true, from, LocalDate.of(2026, 11, 20));
        row(j, "off", "PERIOD", false, from, null);
        // a firm without a row: only an accounting_firms row
        j.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES ('norow', 0, NOW(), 'qa', 'Sem linha')");
        // streams and daily stats in the old shape
        j.update("INSERT INTO capture_stream (id, scope_type, scope_id, provider_key, retrieval_mode, document_type, side, cursor_value,"
                + " version, deleted, created_by, created_date) VALUES ('s1', 'FIRM', 'cshub', 'SIEG', 'NSU', '*', '*', 777, 3, 0, 'qa', NOW())");
        j.update("INSERT INTO capture_stream_daily_stats (id, stream_id, stat_date, created_date) VALUES ('d1', 's1', '2026-11-28', NOW())");

        LocalDate d1129 = LocalDate.of(2026, 11, 29);
        Map<String, String> before = new LinkedHashMap<>();
        for (String f : new String[]{"cshub", "direct", "expired", "off", "norow"}) {
            before.put(f, oldMode(read(j, f), d1129));
        }
        assertThat(before).containsEntry("cshub", "PARALLEL").containsEntry("direct", "NSU").containsEntry("expired", "NSU")
                .containsEntry("off", "PERIOD").containsEntry("norow", "PERIOD");

        flyway(null).migrate();

        for (String f : before.keySet()) {
            assertThat(newMode(read(j, f))).as(f).isEqualTo(before.get(f));
        }
        // a deploy after 29/12: the old rule would flip the CS Hub; the new one does not
        assertThat(oldMode(read(j, "cshub"), LocalDate.of(2026, 12, 30))).isEqualTo("NSU");
        assertThat(newMode(read(j, "cshub"))).isEqualTo("PARALLEL");
        assertThat(read(j, "cshub").get("parallel_exit_approved_at")).isNull();
        assertThat(read(j, "cshub").get("parallel_until")).isNotNull();
        assertThat(read(j, "direct").get("parallel_exit_kind")).isEqualTo("DIRECT");
        assertThat(read(j, "expired").get("parallel_exit_kind")).isEqualTo("DIRECT");
        // data kept, defaults of the new columns
        Map<String, Object> s = j.queryForMap("SELECT * FROM capture_stream WHERE id = 's1'");
        assertThat(s.get("cursor_value")).isEqualTo(777L);
        assertThat(s.get("consecutive_failures")).isEqualTo(0);
        assertThat(s.get("lock_wait_cycles")).isEqualTo(0);
        assertThat(s.get("last_cycle_nsus")).isNull();
        assertThat(s.get("first_load_done_at")).isNull();
        Map<String, Object> d = j.queryForMap("SELECT * FROM capture_stream_daily_stats WHERE id = 'd1'");
        assertThat(d.get("ticks")).isEqualTo(0);
        assertThat(d.get("ticks_up_to_date")).isEqualTo(0);
        assertThat(d.get("period_events_found")).isEqualTo(0);
        assertThat(d.get("max_consecutive_failures")).isEqualTo(0);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM nsu_parallel_checks", Integer.class)).isZero();
        // again: nothing redone, and the approvals did not move
        Object at = read(j, "direct").get("parallel_exit_approved_at");
        var again = flyway(null).migrate();
        assertThat(again.migrationsExecuted).isZero();
        assertThat(read(j, "direct").get("parallel_exit_approved_at")).isEqualTo(at);
        assertThat(flyway(null).validateWithResult().validationSuccessful).isTrue();
    }
}
