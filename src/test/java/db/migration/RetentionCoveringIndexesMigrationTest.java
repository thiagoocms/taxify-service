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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V91_20 (covering indexes of the retentions) over data that already existed: the database goes up to V91_19, gets a
 * company, an NFS-e and an NF-e, then V91_20 runs. Checks the two indexes, that the rows stay as they were, that the
 * first step of the retentions' read is answered from the index alone and that running it again accepts the existing
 * indexes. The busy-table path (lock_wait_timeout) is the same {@link OnlineIndexes} that
 * AssessmentRetentionIndexesMigrationTest covers.
 *
 * <p>Own scratch database (taxify_qa_migr9120), created and dropped by the test; only with DB_HOST=localhost.
 */
@IntegrationTest
class RetentionCoveringIndexesMigrationTest {

    private static final String SCRATCH = "taxify_qa_migr9120";
    private String port;
    private String user;
    private String password;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger migrationLog = (Logger) LoggerFactory.getLogger(V91_20__RetentionCoveringIndexes.class);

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
        flyway("91.19").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES ('f1', 0, NOW(), 'qa', 'Escritorio QA')");
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES ('d1', 0, NOW(), 'qa', '11222333000181', 'CNPJ')");
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active)"
                + " VALUES ('c1', 0, NOW(), 'qa', 'f1', 'd1', 'Empresa QA', 1)");
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " direction, status, issue_date, company_role, metadata_version, icms_st_amount)"
                + " VALUES ('n1', 0, NOW(), 'qa', 'NFE', 'SIEG', 'c1', 'INBOUND', 'AUTHORIZED', '2026-10-05 10:00:00', 'RECIPIENT', 6, 40.00)");
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " direction, status, issue_date, company_role, metadata_version, nfse_competence, iss_withheld, withheld_iss_amount)"
                + " VALUES ('n2', 0, NOW(), 'qa', 'NFSE', 'SIEG', 'c1', 'INBOUND', 'AUTHORIZED', '2026-10-06 10:00:00', 'TAKER', 6,"
                + " '2026-10-06', 1, 12.34)");
        List<Map<String, Object>> before = jdbc.queryForList("SELECT * FROM fiscal_documents ORDER BY id");

        flyway("91.20").migrate();

        assertThat(indexColumns(jdbc, "idx_fd_nfse_retention_cover")).containsExactly("company_id", "document_type", "nfse_competence",
                "deleted", "status", "iss_withheld", "nfse_pis_cofins_withheld", "withheld_irrf_amount", "withheld_csll_amount",
                "withheld_inss_amount");
        assertThat(indexColumns(jdbc, "idx_fd_goods_retention_cover")).containsExactly("company_id", "document_type", "issue_date",
                "deleted", "status", "company_role", "withheld_pis_amount", "withheld_cofins_amount", "withheld_csll_amount",
                "withheld_irrf_amount", "withheld_inss_amount", "icms_st_amount");
        assertThat(jdbc.queryForList("SELECT * FROM fiscal_documents ORDER BY id")).isEqualTo(before);
        assertThat(flyway("91.20").validateWithResult().validationSuccessful).isTrue();
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .startsWith("Created index idx_fd_goods_retention_cover on fiscal_documents online in"));

        // the first step reads only columns of the index (forced here: two rows never make the optimizer prefer it)
        Map<String, Object> plan = jdbc.queryForMap("EXPLAIN SELECT id FROM fiscal_documents FORCE INDEX (idx_fd_nfse_retention_cover)"
                + " WHERE document_type = 'NFSE' AND company_id IN ('c1') AND deleted = 0 AND status <> 'CANCELED'"
                + " AND nfse_competence BETWEEN '2026-10-01' AND '2026-10-31' AND (iss_withheld = 1 OR nfse_pis_cofins_withheld = 1"
                + " OR withheld_irrf_amount > 0 OR withheld_csll_amount > 0 OR withheld_inss_amount > 0)");
        assertThat(String.valueOf(plan.get("Extra"))).as("index only").containsPattern("(^|; )Using index($|;)");
        plan = jdbc.queryForMap("EXPLAIN SELECT id FROM fiscal_documents FORCE INDEX (idx_fd_goods_retention_cover)"
                + " WHERE document_type IN ('NFE', 'NFCE') AND company_id IN ('c1') AND deleted = 0 AND status <> 'CANCELED'"
                + " AND issue_date >= '2026-10-01' AND issue_date < '2026-11-01' AND (withheld_pis_amount > 0"
                + " OR withheld_cofins_amount > 0 OR withheld_csll_amount > 0 OR withheld_irrf_amount > 0 OR withheld_inss_amount > 0"
                + " OR (company_role <> 'ISSUER' AND icms_st_amount > 0))");
        assertThat(String.valueOf(plan.get("Extra"))).as("index only").containsPattern("(^|; )Using index($|;)");

        // run again by hand: the existing indexes are accepted
        try (Connection connection = DriverManager.getConnection(url(SCRATCH), user, password)) {
            new V91_20__RetentionCoveringIndexes().migrate(context(connection));
        }
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .isEqualTo("Index idx_fd_nfse_retention_cover already on fiscal_documents"));
    }

    private static Context context(Connection connection) {
        Context context = mock(Context.class);
        when(context.getConnection()).thenReturn(connection);
        return context;
    }
}
