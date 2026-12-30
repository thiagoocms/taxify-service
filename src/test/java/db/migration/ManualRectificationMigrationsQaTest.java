package db.migration;

import br.com.cshub.taxify.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * QA das V91_99 a V91_102 (spec 2026-12-30 retificacao unitaria): banco levado ate a V91_98 com dados no esquema antigo
 * (escritorio, empresa, nota com item e o catalogo de funcionalidades), depois as migrations novas. Confere que nada existente
 * muda, que fiscal_documents e fiscal_document_items nao ganham coluna, as tres tabelas nascem com defaults e nulabilidade da
 * spec, a chave unica do alvo barra duplicata, a chave de rollout entra uma vez so, desligada (DEVELOPMENT, sem kill switch),
 * e rodar de novo nao refaz nada. Banco descartavel proprio, so em localhost.
 */
@IntegrationTest
class ManualRectificationMigrationsQaTest {

    private static final String SCRATCH = "taxify_qa_migr_manualrect";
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
    void v9199ToV91102KeepTheExistingDataAndCreateTheTablesAndTheKeyAsSpecified() {
        flyway("91.98").migrate();
        JdbcTemplate jdbc = jdbc(SCRATCH);
        assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = ? AND table_name LIKE 'fiscal_document_manual%'",
                String.class, SCRATCH)).isEmpty();

        Timestamp created = Timestamp.valueOf(LocalDateTime.of(2026, 12, 20, 9, 0));
        String firm = UUID.randomUUID().toString();
        String company = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        String note = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Exemplo')", firm, created);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', '11222333000181', 'CNPJ')", document, created);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active) VALUES (?, 0, ?, 'qa', ?, ?, 'Comercio Exemplo Ltda', 1)",
                company, created, firm, document);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id, access_key,"
                + " direction, company_role, status, issue_date, metadata_version, number, total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount,"
                + " cofins_amount) VALUES (?, 0, ?, 'qa', 'NFE', '55', 'SIEG', ?, '26261291111111000199550010000012341000000013', 'INBOUND', 'RECIPIENT',"
                + " 'AUTHORIZED', ?, 0, '1234', 100, 0, 0, 0, 0, 0)", note, created, company, created);
        Map<String, Object> noteBefore = jdbc.queryForMap("SELECT * FROM fiscal_documents WHERE id = ?", note);
        List<String> documentColumns = columns(jdbc, "fiscal_documents");
        List<String> itemColumns = columns(jdbc, "fiscal_document_items");
        Map<String, Object> flagsBefore = jdbc.queryForMap("SELECT COUNT(*) AS n, MAX(version) AS v FROM feature_flags");

        assertThat(flyway("latest").migrate().migrationsExecuted).isGreaterThanOrEqualTo(4);

        assertThat(jdbc.queryForMap("SELECT * FROM fiscal_documents WHERE id = ?", note)).as("nota intacta").isEqualTo(noteBefore);
        assertThat(columns(jdbc, "fiscal_documents")).as("sem coluna nova na tabela grande").isEqualTo(documentColumns);
        assertThat(columns(jdbc, "fiscal_document_items")).as("sem coluna nova na tabela de itens").isEqualTo(itemColumns);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM companies", Integer.class)).isEqualTo(1);

        assertColumn(jdbc, "fiscal_document_manual_rects", "version", "NO", "0");
        assertColumn(jdbc, "fiscal_document_manual_rects", "fingerprint", "YES", null);
        assertColumn(jdbc, "fiscal_document_manual_rects", "company_id", "NO", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_fields", "manual_value", "NO", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_fields", "reason", "NO", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_fields", "item_number", "NO", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_fields", "rule_ack_rule_id", "YES", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_fields", "rule_ack_modified_at", "YES", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_events", "action", "NO", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_events", "reason", "NO", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_events", "created_at", "NO", null);
        assertColumn(jdbc, "fiscal_document_manual_rect_events", "before_value", "YES", null);

        // header: the note is the key; the field is unique per (note, item, field); the company must exist
        jdbc.update("INSERT INTO fiscal_document_manual_rects (document_id, company_id) VALUES (?, ?)", note, company);
        assertThat(jdbc.queryForObject("SELECT version FROM fiscal_document_manual_rects WHERE document_id = ?", Long.class, note)).isZero();
        assertThatThrownBy(() -> jdbc.update("INSERT INTO fiscal_document_manual_rects (document_id, company_id) VALUES (?, ?)", note, company))
                .isInstanceOf(DataIntegrityViolationException.class);
        String insert = "INSERT INTO fiscal_document_manual_rect_fields (id, document_id, company_id, item_number, field, manual_value, reason, deleted,"
                + " created_by, created_date) VALUES (?, ?, ?, ?, ?, '2101', ?, 0, 'qa', ?)";
        String reason = "x".repeat(500);
        jdbc.update(insert, UUID.randomUUID().toString(), note, company, 1, "CFOP", reason, created);
        jdbc.update(insert, UUID.randomUUID().toString(), note, company, 1, "NCM", reason, created);
        jdbc.update(insert, UUID.randomUUID().toString(), note, company, 2, "CFOP", reason, created);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID().toString(), note, company, 1, "CFOP", "duplicado", created))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID().toString(), note, UUID.randomUUID().toString(), 3, "CFOP", "sem empresa", created))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("INSERT INTO fiscal_document_manual_rect_events (id, document_id, company_id, item_number, field, action, reason, rule_updated, created_at)"
                + " VALUES (?, ?, ?, 1, 'CFOP', 'CORRIGIDO', ?, 0, ?)", UUID.randomUUID().toString(), note, company, reason, created);

        // the rollout key: once, off (DEVELOPMENT, no kill switch), the other flags untouched, one SEEDED event
        assertThat(jdbc.queryForList("SELECT stage FROM feature_flags WHERE flag_key = 'taxify.invoices.manual-rectification'", String.class))
                .containsExactly("DEVELOPMENT");
        assertThat(jdbc.queryForObject("SELECT kill_switch FROM feature_flags WHERE flag_key = 'taxify.invoices.manual-rectification'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_flags", Integer.class)).isEqualTo(((Number) flagsBefore.get("n")).intValue() + 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_flag_events e JOIN feature_flags f ON f.id = e.feature_flag_id"
                + " WHERE f.flag_key = 'taxify.invoices.manual-rectification' AND e.event_type = 'SEEDED'", Integer.class)).isEqualTo(1);

        // running again changes nothing
        assertThat(flyway("latest").migrate().migrationsExecuted).isZero();
        flyway("latest").validate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rect_fields", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success = 1 AND version IN ('91.99', '91.100', '91.101', '91.102')",
                String.class)).hasSize(4);
        List<String> indexes = jdbc.queryForList("SELECT DISTINCT index_name FROM information_schema.statistics WHERE table_schema = ?"
                + " AND table_name LIKE 'fiscal_document_manual%'", String.class, SCRATCH);
        assertThat(indexes).contains("uk_fdmrf_target", "ix_fdmre_doc");
    }

    private static List<String> columns(JdbcTemplate jdbc, String table) {
        return jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ?"
                + " ORDER BY ordinal_position", String.class, table);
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
