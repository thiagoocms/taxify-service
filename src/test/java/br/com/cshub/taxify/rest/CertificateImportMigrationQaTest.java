package br.com.cshub.taxify.rest;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA das migrations V91_41/V91_42 sobre dados existentes: banco descartavel (QA_MIG_URL, so localhost) migrado ate a V91_31,
 * com uma empresa e um certificado no esquema antigo; depois a migracao nova. Confere dados preservados, defaults e
 * nulabilidade, reexecucao sem refazer nada e a desistencia (sem travar) com um lock de metadados preso na tabela.
 */
class CertificateImportMigrationQaTest {

    private static final String COLS = "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ";

    @Test
    void migrationsOverExistingData() throws Exception {
        String url = System.getenv("QA_MIG_URL");
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"), "QA_MIG_URL local ausente");
        Flyway.configure().dataSource(url, "root", "root").locations("classpath:db/migration").baselineOnMigrate(true)
                .baselineVersion("0").target("91.31").load().migrate();
        try (Connection c = DriverManager.getConnection(url, "root", "root"); Statement s = c.createStatement()) {
            assertThat(count(s, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'certificate_import_batches'")).isZero();
            assertThat(count(s, COLS + "'company_certificates' AND column_name = 'fingerprint_sha256'")).isZero();
            s.execute("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES ('f1', 0, NOW(6), 'qa', 'Escritorio Mig')");
            s.execute("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES ('d1', 0, NOW(6), 'qa', '11222333000181', 'CNPJ')");
            s.execute("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf) VALUES ('c1', 0, NOW(6), 'qa', 'f1', 'd1', 'Alfa Mig', 1, 'PE')");
            s.execute("INSERT INTO company_certificates (id, company_id, file_path, password_encrypted, valid_until, deleted, created_by, created_date)"
                    + " VALUES ('k1', 'c1', 'certificados/c1-1.pfx.enc', 'enc:abc', '2027-03-10 12:00:00', 0, 'qa', NOW(6))");

            // lock de metadados preso: um SELECT numa transacao aberta em company_certificates
            try (Connection holder = DriverManager.getConnection(url, "root", "root"); Statement hs = holder.createStatement()) {
                holder.setAutoCommit(false);
                hs.executeQuery("SELECT * FROM company_certificates").close();
                long t0 = System.currentTimeMillis();
                try {
                    Flyway.configure().dataSource(url, "root", "root").locations("classpath:db/migration").load().migrate();
                    System.out.println("QA-MIG com lock preso a migracao NAO falhou");
                } catch (org.flywaydb.core.api.FlywayException e) {
                    System.out.println("QA-MIG com lock preso a migracao desistiu com erro (a subida do app aborta; a proxima subida repete)");
                }
                long elapsed = System.currentTimeMillis() - t0;
                System.out.println("QA-MIG lock preso: migrate terminou em " + elapsed + " ms; colunas criadas com lock preso="
                        + count(s, COLS + "'company_certificates' AND column_name = 'fingerprint_sha256'"));
                assertThat(elapsed).as("desiste sem travar").isLessThan(60_000);
                holder.rollback();
            }
            // proxima rodada (lock liberado) completa o que foi pulado
            Flyway.configure().dataSource(url, "root", "root").locations("classpath:db/migration").load().migrate();
        }
        try (Connection c = DriverManager.getConnection(url, "root", "root"); Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("SELECT file_path, password_encrypted, valid_until, fingerprint_sha256, import_batch_id FROM company_certificates WHERE id = 'k1'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("file_path")).isEqualTo("certificados/c1-1.pfx.enc");
                assertThat(rs.getString("password_encrypted")).isEqualTo("enc:abc");
                assertThat(rs.getTimestamp("valid_until")).isNotNull();
                assertThat(rs.getString("fingerprint_sha256")).isNull();
                assertThat(rs.getString("import_batch_id")).isNull();
            }
            assertThat(count(s, "SELECT COUNT(*) FROM company_certificates")).isEqualTo(1);
            assertThat(str(s, "SELECT CONCAT(column_type, '/', is_nullable) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'company_certificates' AND column_name = 'fingerprint_sha256'")).isEqualTo("char(64)/YES");
            assertThat(str(s, "SELECT CONCAT(column_type, '/', is_nullable) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'company_certificates' AND column_name = 'import_batch_id'")).isEqualTo("varchar(36)/YES");
            assertThat(count(s, "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'company_certificates' AND index_name = 'idx_company_certificates_import_batch'")).isEqualTo(1);
            assertThat(count(s, "SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema = DATABASE() AND constraint_name = 'fk_company_certificates_import_batch'")).isEqualTo(1);
            assertThat(count(s, COLS + "'certificate_import_batches' AND column_default = '0' AND is_nullable = 'NO' AND data_type = 'int'")).isEqualTo(15);
            assertThat(str(s, "SELECT is_nullable FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'certificate_import_batches' AND column_name = 'finished_at'")).isEqualTo("YES");
            s.execute("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login, name, email, password) VALUES ('u1', 0, NOW(6), 'qa', 'ADMIN', 'f1', 'd1', 'mig.qa', 'Pessoa', 'm@exemplo.test', 'x')");
            s.execute("INSERT INTO certificate_import_batches (id, accounting_firm_id, user_id, started_at, expected_files, created_by, created_date) VALUES ('b1', 'f1', 'u1', NOW(6), 3, 'qa', NOW(6))");
            assertThat(count(s, "SELECT linked + replaced + error + processed_files FROM certificate_import_batches WHERE id = 'b1'")).isZero();
            int before = count(s, "SELECT COUNT(*) FROM flyway_schema_history");
            Flyway.configure().dataSource(url, "root", "root").locations("classpath:db/migration").load().migrate();
            assertThat(count(s, "SELECT COUNT(*) FROM flyway_schema_history")).isEqualTo(before);
            System.out.println("QA-MIG ultimas: " + str(s, "SELECT GROUP_CONCAT(version) FROM (SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 4) t"));
        }
    }

    private static int count(Statement s, String sql) throws Exception {
        try (ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static String str(Statement s, String sql) throws Exception {
        try (ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
