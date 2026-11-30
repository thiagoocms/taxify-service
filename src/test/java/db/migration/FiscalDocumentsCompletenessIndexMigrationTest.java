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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V91_23 (the capture panel's completeness index) over data that already existed: the database goes up to V91_22, gets a
 * company and two notes, then V91_23 runs. Checks the index, that the rows stay as they were and that running it again
 * accepts the existing index. Own scratch database (taxify_qa_migr9123), created and dropped by the test; only with
 * DB_HOST=localhost.
 */
@IntegrationTest
class FiscalDocumentsCompletenessIndexMigrationTest {

    private static final String SCRATCH = "taxify_qa_migr9123";
    private String port;
    private String user;
    private String password;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger migrationLog = (Logger) LoggerFactory.getLogger(V91_23__FiscalDocumentsCompletenessIndex.class);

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

    private List<String> indexColumns(JdbcTemplate jdbc) {
        return jdbc.queryForList("SELECT column_name FROM information_schema.statistics WHERE table_schema = ?"
                + " AND table_name = 'fiscal_documents' AND index_name = 'idx_fd_company_type_issue_role' ORDER BY seq_in_index",
                String.class, SCRATCH);
    }

    @Test
    void onExistingData() throws Exception {
        flyway("91.22").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        assertThat(indexColumns(jdbc)).isEmpty();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES ('f1', 0, NOW(), 'qa', 'Escritorio QA')");
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES ('d1', 0, NOW(), 'qa', '11222333000181', 'CNPJ')");
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active)"
                + " VALUES ('c1', 0, NOW(), 'qa', 'f1', 'd1', 'Empresa QA', 1)");
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " direction, status, issue_date, company_role, metadata_version)"
                + " VALUES ('n1', 0, NOW(), 'qa', 'NFE', 'SIEG', 'c1', 'INBOUND', 'AUTHORIZED', '2026-10-05 10:00:00', 'RECIPIENT', 6)");
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " direction, status, issue_date, company_role, metadata_version)"
                + " VALUES ('n2', 0, NOW(), 'qa', 'CTE', 'SEFAZ_DFE', 'c1', 'INBOUND', 'AUTHORIZED', '2026-10-06 10:00:00', 'TAKER', 6)");

        flyway("91.23").migrate();

        assertThat(indexColumns(jdbc)).containsExactly("company_id", "document_type", "issue_date", "company_role", "deleted");
        assertThat(jdbc.queryForList("SELECT CONCAT(id, ':', document_type, ':', company_role) FROM fiscal_documents ORDER BY id",
                String.class)).containsExactly("n1:NFE:RECIPIENT", "n2:CTE:TAKER");
        assertThat(flyway("91.23").validateWithResult().validationSuccessful).isTrue();
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .startsWith("Created index idx_fd_company_type_issue_role on fiscal_documents online in"));

        // run again by hand: the existing index is accepted
        try (Connection connection = DriverManager.getConnection(url(SCRATCH), user, password)) {
            Context context = mock(Context.class);
            when(context.getConnection()).thenReturn(connection);
            new V91_23__FiscalDocumentsCompletenessIndex().migrate(context);
        }
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .isEqualTo("Index idx_fd_company_type_issue_role already on fiscal_documents"));
    }
}
