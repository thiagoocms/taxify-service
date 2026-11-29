package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V91_17 (indexes of the assessment and the retentions) over data that already existed: the database goes up to
 * V91_16, gets a company and two notes, then V91_17 runs. Checks the two indexes, that the rows stay as they were, that
 * running it again accepts the existing indexes and that, with the metadata lock held by another transaction, it gives
 * up in {@code lock_wait_timeout} (10 s) with the warning, without hanging or failing - and gives the session value back.
 *
 * <p>Own scratch database (taxify_qa_migr9117), created and dropped by the test; only with DB_HOST=localhost.
 */
@IntegrationTest
class AssessmentRetentionIndexesMigrationTest {

    private static final String SCRATCH = "taxify_qa_migr9117";
    private String port;
    private String user;
    private String password;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger migrationLog = (Logger) LoggerFactory.getLogger(V91_17__AssessmentRetentionIndexes.class);

    @BeforeEach
    void createScratchDatabase() {
        port = System.getenv().getOrDefault("DB_PORT", "3306");
        user = System.getenv().getOrDefault("DB_USER", "root");
        password = System.getenv().getOrDefault("DB_PASSWORD", "root");
        JdbcTemplate admin = jdbc("");
        admin.execute("DROP DATABASE IF EXISTS " + SCRATCH);
        admin.execute("CREATE DATABASE " + SCRATCH + " CHARACTER SET utf8mb4");
        logs.start();
        migrationLog.addAppender(logs);
    }

    @AfterEach
    void dropScratchDatabase() {
        migrationLog.detachAppender(logs);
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

    private List<String> indexColumns(JdbcTemplate jdbc, String index) {
        return jdbc.queryForList("SELECT column_name FROM information_schema.statistics WHERE table_schema = ?"
                + " AND table_name = 'fiscal_documents' AND index_name = ? ORDER BY seq_in_index", String.class, SCRATCH, index);
    }

    @Test
    void onExistingData() throws Exception {
        flyway("91.16").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES ('f1', 0, NOW(), 'qa', 'Escritorio QA')");
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES ('d1', 0, NOW(), 'qa', '11222333000181', 'CNPJ')");
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active)"
                + " VALUES ('c1', 0, NOW(), 'qa', 'f1', 'd1', 'Empresa QA', 1)");
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " direction, status, issue_date, company_role, metadata_version, review_status)"
                + " VALUES ('n1', 0, NOW(), 'qa', 'NFE', 'SIEG', 'c1', 'INBOUND', 'AUTHORIZED', '2026-10-05 10:00:00', 'RECIPIENT', 6, 'PENDING')");
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " direction, status, issue_date, company_role, metadata_version, nfse_competence, iss_withheld)"
                + " VALUES ('n2', 0, NOW(), 'qa', 'NFSE', 'SIEG', 'c1', 'INBOUND', 'AUTHORIZED', '2026-10-06 10:00:00', 'TAKER', 6,"
                + " '2026-10-06', 1)");

        flyway("91.17").migrate();

        assertThat(indexColumns(jdbc, "idx_fd_company_issue_cover"))
                .containsExactly("company_id", "issue_date", "document_type", "direction", "status", "deleted", "review_status");
        assertThat(indexColumns(jdbc, "idx_fd_company_type_competence")).containsExactly("company_id", "document_type", "nfse_competence");
        assertThat(jdbc.queryForList("SELECT CONCAT(id, ':', document_type, ':', COALESCE(review_status, '-')) FROM fiscal_documents"
                + " ORDER BY id", String.class)).containsExactly("n1:NFE:PENDING", "n2:NFSE:-");
        assertThat(flyway("91.17").validateWithResult().validationSuccessful).isTrue();
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .startsWith("Created index idx_fd_company_issue_cover on fiscal_documents online in"));

        // run again by hand: the existing indexes are accepted
        try (Connection connection = DriverManager.getConnection(url(SCRATCH), user, password)) {
            new V91_17__AssessmentRetentionIndexes().migrate(context(connection));
        }
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .isEqualTo("Index idx_fd_company_type_competence already on fiscal_documents"));
    }

    /** The deploy never hangs on a long transaction: 10 s waiting for the metadata lock, then the warning and no index. */
    @Test
    void givesUpOnABusyTableWithTheDeployWarning() throws Exception {
        flyway("91.17").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        jdbc.execute("ALTER TABLE fiscal_documents DROP INDEX idx_fd_company_type_competence");

        try (Connection holder = DriverManager.getConnection(url(SCRATCH), user, password);
             Connection migration = DriverManager.getConnection(url(SCRATCH), user, password)) {
            holder.setAutoCommit(false);
            try (Statement statement = holder.createStatement(); ResultSet ignored = statement.executeQuery(
                    "SELECT * FROM fiscal_documents LIMIT 1")) {
                // the open transaction holds a metadata lock on the table until it ends
                try (Statement before = migration.createStatement()) {
                    before.execute("SET SESSION lock_wait_timeout = 31536000");
                }
                long started = System.currentTimeMillis();
                new V91_17__AssessmentRetentionIndexes().migrate(context(migration));
                assertThat(System.currentTimeMillis() - started).isBetween(8_000L, 60_000L);
                try (Statement after = migration.createStatement();
                     ResultSet lockWait = after.executeQuery("SELECT @@SESSION.lock_wait_timeout")) {
                    lockWait.next();
                    assertThat(lockWait.getLong(1)).as("the session value is given back").isEqualTo(31536000L);
                }
            } finally {
                holder.rollback();
            }
        }
        assertThat(indexColumns(jdbc, "idx_fd_company_type_competence")).isEmpty();
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .startsWith("assessment.index.not.created index=idx_fd_company_type_competence table=fiscal_documents:"
                        + " online DDL refused or metadata lock not obtained in 10 s - create it by hand off hours: ALTER TABLE"
                        + " fiscal_documents ADD INDEX idx_fd_company_type_competence (company_id, document_type, nfse_competence),"
                        + " ALGORITHM=INPLACE, LOCK=NONE ("));
    }

    private static Context context(Connection connection) {
        Context context = mock(Context.class);
        when(context.getConnection()).thenReturn(connection);
        return context;
    }
}
