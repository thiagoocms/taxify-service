package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA da V91_86 (spec 2026-12-10) sobre dados existentes de dominio_exports: banco levado ate a V91_85, linhas gravadas no
 * esquema antigo, depois a V91_86. Confere format 'TXT' nas linhas antigas, mirrored_* nulos, nulabilidade/defaults, insert
 * da versao anterior sem as colunas novas, e que rodar de novo nao refaz. Banco descartavel proprio, so em localhost.
 */
@IntegrationTest
class DominioExportsXmlMirrorMigrationQaTest {

    private static final String SCRATCH = "taxify_qa_migr_xes";
    private String port;
    private String user;
    private String password;

    @BeforeEach
    void create() {
        port = System.getenv().getOrDefault("DB_PORT", "3306");
        user = System.getenv().getOrDefault("DB_USER", "root");
        password = System.getenv().getOrDefault("DB_PASSWORD", "root");
        String host = System.getenv().getOrDefault("DB_HOST", "localhost");
        org.junit.jupiter.api.Assumptions.assumeTrue(host.equals("localhost") || host.equals("127.0.0.1"), "somente local");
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

    @Test
    void v9186KeepsTheOldHistoryAsTxt() {
        flyway("91.85").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema = ? AND table_name = 'dominio_exports'",
                String.class, SCRATCH)).doesNotContain("format", "mirrored_notes", "mirrored_items");

        Timestamp created = Timestamp.valueOf(LocalDateTime.of(2026, 12, 8, 9, 0));
        String firm = UUID.randomUUID().toString();
        String company = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Exemplo')", firm, created);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', '11222333000181', 'CNPJ')", document, created);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active) VALUES (?, 0, ?, 'qa', ?, ?, 'Comercio Exemplo Ltda', 1)",
                company, created, firm, document);
        String insert = "INSERT INTO dominio_exports (id, accounting_firm_id, company_id, created_date, period_start, period_end, exported_notes,"
                + " exported_items, excluded_notes, include_divergent, file_sha256) VALUES (?, ?, ?, ?, '2026-11-01', '2026-11-30', ?, ?, 1, 0, ?)";
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        jdbc.update(insert, a, firm, company, created, 10, 25, "a".repeat(64));
        jdbc.update(insert, b, firm, company, created, 3, 4, "b".repeat(64));

        assertThat(flyway("latest").migrate().migrationsExecuted).isGreaterThanOrEqualTo(1);

        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM dominio_exports ORDER BY exported_notes");
        assertThat(rows).hasSize(2);
        for (Map<String, Object> row : rows) {
            assertThat(row.get("format")).isEqualTo("TXT");
            assertThat(row.get("mirrored_notes")).isNull();
            assertThat(row.get("mirrored_items")).isNull();
        }
        assertThat(rows.get(0).get("file_sha256")).isEqualTo("b".repeat(64));
        assertThat(((Number) rows.get(1).get("exported_items")).intValue()).isEqualTo(25);
        Map<String, Object> format = jdbc.queryForMap("SELECT column_default, is_nullable, column_type FROM information_schema.columns"
                + " WHERE table_schema = ? AND table_name = 'dominio_exports' AND column_name = 'format'", SCRATCH);
        assertThat(format).containsEntry("IS_NULLABLE", "NO").containsEntry("COLUMN_DEFAULT", "TXT").containsEntry("COLUMN_TYPE", "varchar(20)");
        for (String column : List.of("mirrored_notes", "mirrored_items")) {
            Map<String, Object> meta = jdbc.queryForMap("SELECT is_nullable, column_type FROM information_schema.columns"
                    + " WHERE table_schema = ? AND table_name = 'dominio_exports' AND column_name = ?", SCRATCH, column);
            assertThat(meta).containsEntry("IS_NULLABLE", "YES").containsEntry("COLUMN_TYPE", "int");
        }
        // previous app version (no new columns) still inserts, and gets TXT
        String c = UUID.randomUUID().toString();
        jdbc.update(insert, c, firm, company, created, 1, 1, "c".repeat(64));
        assertThat(jdbc.queryForObject("SELECT format FROM dominio_exports WHERE id = ?", String.class, c)).isEqualTo("TXT");

        assertThat(flyway("latest").migrate().migrationsExecuted).isZero();
        flyway("latest").validate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dominio_exports", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success = 1 AND version = '91.86'", String.class)).hasSize(1);
    }
}
