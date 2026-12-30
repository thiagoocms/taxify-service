package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * QA: V91_27 to V91_31 (fechamento do mes, F1) on a database that already had the master's data (V91_26 applied): data kept, columns
 * and defaults, FKs and unique keys, the seed of the feature, a second run does nothing, and a metadata lock held on {@code companies}
 * does not hang the migration. Scratch database of the local MySQL ({@code taxify_qa_fmq}), created and dropped here.
 */
@IntegrationTest
class MonthClosingMigrationsQaTest {

    private static final String SCRATCH = "taxify_qa_fmq";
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

    private String url(String database) {
        return "jdbc:mysql://localhost:" + port + "/" + database + "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true";
    }

    private JdbcTemplate jdbc(String database) {
        return new JdbcTemplate(new DriverManagerDataSource(url(database), user, password));
    }

    private Flyway flyway(String target) {
        return Flyway.configure().dataSource(url(SCRATCH), user, password).locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("0").target(target).load();
    }

    private String seedOldData(JdbcTemplate jdbc) {
        Timestamp at = Timestamp.valueOf(LocalDateTime.of(2026, 11, 20, 9, 0));
        String firm = UUID.randomUUID().toString();
        String doc = UUID.randomUUID().toString();
        String company = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Exemplo')", firm, at);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', '11222333000181', 'CNPJ')", doc, at);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, 'Empresa Exemplo Ltda', 1, 'PE')", company, at, firm, doc);
        return company;
    }

    @Test
    void migratesOverTheMasterDataKeepsItAndRunsOnce() {
        flyway("91.26").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ? AND table_name IN"
                + " ('obligation_types','calendar_holidays','company_obligation_settings','company_obligations')", Integer.class, SCRATCH)).isZero();
        String company = seedOldData(jdbc);
        int flagsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM feature_flags", Integer.class);
        long revisionBefore = jdbc.queryForObject("SELECT revision FROM feature_flag_revision WHERE id = 1", Long.class);

        MigrateResult result = flyway("latest").migrate();
        assertThat(result.success).isTrue();
        assertThat(result.migrations.stream().map(m -> m.version).toList()).contains("91.27", "91.28", "91.29", "91.30", "91.31");

        // old data untouched
        assertThat(jdbc.queryForObject("SELECT name FROM companies WHERE id = ?", String.class, company)).isEqualTo("Empresa Exemplo Ltda");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_flags", Integer.class)).isEqualTo(flagsBefore + 4); // + the 2 of the state portal (V91_77) + the manual rectification (V91_102)
        assertThat(jdbc.queryForObject("SELECT revision FROM feature_flag_revision WHERE id = 1", Long.class)).isEqualTo(revisionBefore + 3);
        Map<String, Object> flag = jdbc.queryForMap("SELECT stage, kill_switch, requires_owner, version FROM feature_flags WHERE flag_key = 'taxify.fiscal.month-closing-board'");
        assertThat(flag.get("stage")).isEqualTo("DEVELOPMENT");
        assertThat(String.valueOf(flag.get("kill_switch"))).isIn("false", "0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_flag_events e JOIN feature_flags f ON f.id = e.feature_flag_id WHERE f.flag_key = 'taxify.fiscal.month-closing-board' AND e.event_type = 'SEEDED'", Integer.class)).isEqualTo(1);

        // columns, nullability and defaults
        List<Map<String, Object>> cols = jdbc.queryForList("SELECT table_name t, column_name c, is_nullable n, column_default d, column_type ty FROM information_schema.columns"
                + " WHERE table_schema = ? AND table_name IN ('obligation_types','calendar_holidays','company_obligation_settings','company_obligations')", SCRATCH);
        assertThat(cols).extracting(m -> m.get("t") + "." + m.get("c")).contains("obligation_types.due_month_offset", "obligation_types.regimes", "calendar_holidays.holiday_date",
                "company_obligations.amount", "company_obligations.version", "company_obligation_settings.from_competence");
        assertThat(col(cols, "obligation_types", "due_month_offset").get("d")).isEqualTo("1");
        assertThat(col(cols, "obligation_types", "due_day").get("n")).isEqualTo("YES");
        assertThat(col(cols, "obligation_types", "source_reference").get("n")).isEqualTo("NO");
        assertThat(col(cols, "company_obligations", "amount").get("ty").toString()).isEqualTo("decimal(19,2)");
        assertThat(col(cols, "company_obligations", "version").get("d")).isEqualTo("0");
        assertThat(col(cols, "calendar_holidays", "uf").get("d")).isEqualTo("");

        // constraints work
        String type = UUID.randomUUID().toString();
        Timestamp at = Timestamp.valueOf(LocalDateTime.of(2026, 11, 20, 9, 0));
        String insertType = "INSERT INTO obligation_types (id, code, version, name, kind, periodicity, due_rule, non_business_day_rule, default_mode, source_reference,"
                + " valid_from, status, created_by, created_date) VALUES (?, 'QA_MIG', 1, 'x', 'DECLARATION', 'MONTHLY', 'FIXED_DAY', 'NEXT', 'AUTO', 'fonte', '2026-01-01', 'DRAFT', 'qa', ?)";
        jdbc.update(insertType, type, at);
        assertThatThrownBy(() -> jdbc.update(insertType, UUID.randomUUID().toString(), at)).isInstanceOf(DataIntegrityViolationException.class);
        String firm = jdbc.queryForObject("SELECT accounting_firm_id FROM companies WHERE id = ?", String.class, company);
        String insertMark = "INSERT INTO company_obligations (id, accounting_firm_id, company_id, obligation_code, obligation_type_id, obligation_version, competence, status,"
                + " created_by, created_date) VALUES (?, ?, ?, 'QA_MIG', ?, 1, '2026-11-01', 'DONE', 'qa', ?)";
        jdbc.update(insertMark, UUID.randomUUID().toString(), firm, company, type, at);
        assertThatThrownBy(() -> jdbc.update(insertMark, UUID.randomUUID().toString(), firm, company, type, at)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insertMark, UUID.randomUUID().toString(), firm, UUID.randomUUID().toString(), type, at))
                .as("FK to companies").isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT version FROM company_obligations WHERE company_id = ?", Long.class, company)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema = ? AND constraint_type = 'FOREIGN KEY'"
                + " AND table_name IN ('company_obligations','company_obligation_settings')", Integer.class, SCRATCH)).isEqualTo(3);

        // second run: nothing to do; the seed called again changes nothing
        MigrateResult again = flyway("latest").migrate();
        assertThat(again.migrationsExecuted).isZero();
        long revision = jdbc.queryForObject("SELECT revision FROM feature_flag_revision WHERE id = 1", Long.class);
        V91_31__MonthClosingFeatureSeed.seed(jdbc, LocalDateTime.of(2026, 12, 1, 0, 0));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_flags WHERE flag_key = 'taxify.fiscal.month-closing-board'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT revision FROM feature_flag_revision WHERE id = 1", Long.class)).isEqualTo(revision);
    }

    private static Map<String, Object> col(List<Map<String, Object>> cols, String table, String column) {
        return cols.stream().filter(m -> table.equals(m.get("t")) && column.equals(m.get("c"))).findFirst().orElseThrow();
    }

    @Test
    void aMetadataLockOnCompaniesDoesNotHangTheMigration() throws Exception {
        flyway("91.26").migrate();
        seedOldData(jdbc(SCRATCH));
        try (Connection locker = DriverManager.getConnection(url(SCRATCH), user, password); Statement st = locker.createStatement()) {
            st.execute("LOCK TABLES companies WRITE");
            long t0 = System.nanoTime();
            CompletableFuture<Object> run = CompletableFuture.supplyAsync(() -> {
                try {
                    return flyway("latest").migrate();
                } catch (RuntimeException e) {
                    return e;
                }
            });
            Object outcome;
            try {
                outcome = run.get(120, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                outcome = "HANG";
            }
            long seconds = (System.nanoTime() - t0) / 1_000_000_000;
            System.out.println("QA-MIG lock on companies: outcome=" + (outcome instanceof Throwable t ? t.getClass().getSimpleName() + ": " + t.getMessage() : outcome.getClass().getSimpleName())
                    + " after " + seconds + " s");
            st.execute("UNLOCK TABLES");
            assertThat(outcome).as("the migration must give up instead of hanging").isNotEqualTo("HANG");
        }
        // with the lock released a new run finishes the job
        MigrateResult finish = flyway("latest").migrate();
        assertThat(finish.success).isTrue();
        assertThat(jdbc(SCRATCH).queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ? AND table_name IN"
                + " ('obligation_types','calendar_holidays','company_obligation_settings','company_obligations')", Integer.class, SCRATCH)).isEqualTo(4);
        assertThat(jdbc(SCRATCH).queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema = ? AND constraint_type = 'FOREIGN KEY'"
                + " AND table_name IN ('company_obligations','company_obligation_settings')", Integer.class, SCRATCH)).as("characterization: the FKs that gave up under the lock are NOT recreated by a second run (Flyway recorded the versions as applied); only fk_company_obligations_type was created").isEqualTo(1);
    }
}
