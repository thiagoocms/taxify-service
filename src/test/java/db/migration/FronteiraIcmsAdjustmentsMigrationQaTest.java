package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * QA das V91_97 e V91_98 (spec 2026-12-30 "Ajustar ICMS"): banco levado ate a V91_96 com dados no esquema antigo (escritorio,
 * empresa e regras da Fronteira), depois as migrations novas. Confere que nada existente muda, as duas tabelas nascem com os
 * defaults e a nulabilidade da spec, a chave unica do alvo barra duplicata, o motivo com "→" e 500 caracteres cabe, e rodar de
 * novo nao refaz nada. Banco descartavel proprio, so em localhost.
 */
@IntegrationTest
class FronteiraIcmsAdjustmentsMigrationQaTest {

    private static final String SCRATCH = "taxify_qa_migr_adjust";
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
        admin.execute("CREATE DATABASE " + SCRATCH + " CHARACTER SET utf8mb4");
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
    void v9197AndV9198KeepTheExistingDataAndCreateTheTablesAsSpecified() {
        flyway("91.96").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = ? AND table_name LIKE 'fronteira_icms%'",
                String.class, SCRATCH)).isEmpty();

        Timestamp created = Timestamp.valueOf(LocalDateTime.of(2026, 12, 20, 9, 0));
        String firm = UUID.randomUUID().toString();
        String company = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Exemplo')", firm, created);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', '11222333000181', 'CNPJ')", document, created);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active) VALUES (?, 0, ?, 'qa', ?, ?, 'Comercio Exemplo Ltda', 1)",
                company, created, firm, document);
        String rule = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fronteira_rules (id, deleted, created_date, created_by, company_id, kind, ncm, aliquota, enabled, reviewed_by)"
                + " VALUES (?, 0, ?, 'qa', ?, 'ALIQUOTA_INTERNA', '8504', 18, 1, 'fiscal.exemplo')", rule, created, company);
        Map<String, Object> before = jdbc.queryForMap("SELECT * FROM fronteira_rules WHERE id = ?", rule);

        assertThat(flyway("latest").migrate().migrationsExecuted).isGreaterThanOrEqualTo(2);

        assertThat(jdbc.queryForMap("SELECT * FROM fronteira_rules WHERE id = ?", rule)).as("regra intacta").isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM companies", Integer.class)).isEqualTo(1);

        assertColumn(jdbc, "fronteira_icms_adjustments", "item_number", "NO", "0");
        assertColumn(jdbc, "fronteira_icms_adjustments", "version", "NO", "0");
        assertColumn(jdbc, "fronteira_icms_adjustments", "calculated_value", "YES", null);
        assertColumn(jdbc, "fronteira_icms_adjustments", "adjusted_value", "NO", null);
        assertColumn(jdbc, "fronteira_icms_adjustments", "reason", "NO", null);
        assertColumn(jdbc, "fronteira_icms_adjustments", "period", "NO", null);
        assertColumn(jdbc, "fronteira_icms_adjustment_events", "previous_adjusted_value", "YES", null);
        assertColumn(jdbc, "fronteira_icms_adjustment_events", "adjusted_value", "YES", null);
        assertColumn(jdbc, "fronteira_icms_adjustment_events", "calculated_value", "YES", null);
        assertColumn(jdbc, "fronteira_icms_adjustment_events", "reason", "NO", null);
        assertThat(jdbc.queryForObject("SELECT column_type FROM information_schema.columns WHERE table_schema = ?"
                + " AND table_name = 'fronteira_icms_adjustments' AND column_name = 'adjusted_value'", String.class, SCRATCH))
                .isEqualToIgnoringCase("decimal(15,2)");

        // the target is unique per (company, period, document, item); the reason takes 500 chars with an arrow
        String doc = UUID.randomUUID().toString();
        String insert = "INSERT INTO fronteira_icms_adjustments (id, company_id, period, document_id, item_number, mode, adjusted_value, calculated_value,"
                + " reason, deleted, created_by, created_date) VALUES (?, ?, '2026-12', ?, ?, 'VALOR', ?, ?, ?, 0, 'qa', ?)";
        String reason = ("Benefício → fictício ").repeat(30).substring(0, 500);
        jdbc.update(insert, UUID.randomUUID().toString(), company, doc, 0, new BigDecimal("999999999.99"), new BigDecimal("1.00"), reason, created);
        assertThat(jdbc.queryForObject("SELECT reason FROM fronteira_icms_adjustments WHERE document_id = ?", String.class, doc)).isEqualTo(reason);
        assertThat(jdbc.queryForObject("SELECT version FROM fronteira_icms_adjustments WHERE document_id = ?", Long.class, doc)).isZero();
        jdbc.update(insert, UUID.randomUUID().toString(), company, doc, 1, BigDecimal.ZERO, null, "motivo de item", created);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID().toString(), company, doc, 0, BigDecimal.ONE, BigDecimal.TEN, "duplicado", created))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID().toString(), UUID.randomUUID().toString(), doc, 5, BigDecimal.ONE, BigDecimal.TEN, "sem empresa", created))
                .isInstanceOf(DataIntegrityViolationException.class);

        // running again changes nothing
        assertThat(flyway("latest").migrate().migrationsExecuted).isZero();
        flyway("latest").validate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fronteira_icms_adjustments", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success = 1 AND version IN ('91.97', '91.98')", String.class)).hasSize(2);
        List<String> indexes = jdbc.queryForList("SELECT DISTINCT index_name FROM information_schema.statistics WHERE table_schema = ?"
                + " AND table_name IN ('fronteira_icms_adjustments', 'fronteira_icms_adjustment_events')", String.class, SCRATCH);
        assertThat(indexes).contains("uk_fia_target", "ix_fiae_doc");
    }

    private void assertColumn(JdbcTemplate jdbc, String table, String column, String nullable, String defaultValue) {
        Map<String, Object> meta = jdbc.queryForMap("SELECT is_nullable, column_default FROM information_schema.columns WHERE table_schema = ?"
                + " AND table_name = ? AND column_name = ?", SCRATCH, table, column);
        assertThat(meta.get("IS_NULLABLE")).as(table + "." + column).isEqualTo(nullable);
        if (defaultValue == null) {
            assertThat(meta.get("COLUMN_DEFAULT")).as(table + "." + column + " default").isNull();
        } else {
            assertThat(String.valueOf(meta.get("COLUMN_DEFAULT"))).as(table + "." + column + " default").isEqualTo(defaultValue);
        }
    }
}
