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
 * QA da V91_95 (spec 2026-12-28) sobre dados existentes de fronteira_rules: banco levado ate a V91_86, regras gravadas no
 * esquema antigo (de uma empresa e geral), depois a V91_95. Confere que as regras seguem iguais com cfops nulo (vale para
 * qualquer CFOP), coluna nullable varchar(100) sem default, insert da versao anterior (sem a coluna) ainda funciona, e que
 * rodar de novo nao refaz nada. Banco descartavel proprio, so em localhost.
 */
@IntegrationTest
class FronteiraRuleCfopsMigrationQaTest {

    private static final String SCRATCH = "taxify_qa_migr_cfops";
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
    void v9195KeepsTheExistingRulesForAnyCfop() {
        flyway("91.86").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema = ? AND table_name = 'fronteira_rules'",
                String.class, SCRATCH)).doesNotContain("cfops");

        Timestamp created = Timestamp.valueOf(LocalDateTime.of(2026, 12, 20, 9, 0));
        String firm = UUID.randomUUID().toString();
        String company = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Exemplo')", firm, created);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', '11222333000181', 'CNPJ')", document, created);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active) VALUES (?, 0, ?, 'qa', ?, ?, 'Comercio Exemplo Ltda', 1)",
                company, created, firm, document);
        String insert = "INSERT INTO fronteira_rules (id, deleted, created_date, created_by, company_id, kind, ncm, aliquota, enabled, reviewed_by)"
                + " VALUES (?, 0, ?, 'qa', ?, 'ALIQUOTA_INTERNA', ?, ?, 1, ?)";
        String own = UUID.randomUUID().toString();
        String global = UUID.randomUUID().toString();
        String checked = UUID.randomUUID().toString();
        jdbc.update(insert, own, created, company, "8504", 18, null);
        jdbc.update(insert, global, created, null, "3004", 12, null);
        jdbc.update(insert, checked, created, company, "2204", 25, "fiscal.exemplo");

        assertThat(flyway("latest").migrate().migrationsExecuted).isGreaterThanOrEqualTo(1);

        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM fronteira_rules ORDER BY ncm");
        assertThat(rows).hasSize(3);
        for (Map<String, Object> row : rows) {
            assertThat(row.get("cfops")).as("regra antiga vale para qualquer CFOP").isNull();
        }
        assertThat(rows.get(0).get("ncm")).isEqualTo("2204");
        assertThat(rows.get(0).get("reviewed_by")).as("conferida continua conferida").isEqualTo("fiscal.exemplo");
        assertThat(((Number) rows.get(1).get("aliquota")).doubleValue()).isEqualTo(12.0);
        assertThat(rows.get(1).get("company_id")).as("regra geral continua geral").isNull();
        Map<String, Object> meta = jdbc.queryForMap("SELECT column_default, is_nullable, column_type FROM information_schema.columns"
                + " WHERE table_schema = ? AND table_name = 'fronteira_rules' AND column_name = 'cfops'", SCRATCH);
        assertThat(meta).containsEntry("IS_NULLABLE", "YES").containsEntry("COLUMN_TYPE", "varchar(100)");
        assertThat(meta.get("COLUMN_DEFAULT")).isNull();

        // the previous version of the application (without the column) still inserts, and the rule has no CFOP
        String old = UUID.randomUUID().toString();
        jdbc.update(insert, old, created, company, "9503", 20, null);
        assertThat(jdbc.queryForObject("SELECT cfops FROM fronteira_rules WHERE id = ?", String.class, old)).isNull();
        // and the new column takes the 20 x 4 + 19 commas
        String twenty = String.join(",", java.util.stream.IntStream.rangeClosed(1101, 1120).mapToObj(String::valueOf).toList());
        jdbc.update("UPDATE fronteira_rules SET cfops = ? WHERE id = ?", twenty, own);
        assertThat(jdbc.queryForObject("SELECT cfops FROM fronteira_rules WHERE id = ?", String.class, own)).hasSize(99);

        assertThat(flyway("latest").migrate().migrationsExecuted).isZero();
        flyway("latest").validate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_rules", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success = 1 AND version = '91.95'", String.class)).hasSize(1);
    }
}
