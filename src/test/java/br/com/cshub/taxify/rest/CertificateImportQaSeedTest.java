package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;

/** Massa ficticia para o teste visual (so com QA_SEED=1 e banco local). Nao limpa: o banco descartavel some no stop. */
@TaxifySpringBootTest
class CertificateImportQaSeedTest {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder encoder;

    @Test
    void seed() {
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue("1".equals(System.getenv("QA_SEED")) && url.startsWith("jdbc:mysql://localhost:"));
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        String firm = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Visual QA')", firm, now);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date) VALUES (?, ?, 'ACTIVE', 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), firm, now);
        user(firm, "qa.admin", "ADMIN", null, "52998224725", now);
        user(firm, "qa.fiscal", "EMPLOYEE", "FISCAL", "11144477735", now);
        company(firm, "Alfa Matriz Ltda", "11222333000181", now);
        company(firm, "Beta Ltda", "77888999000181", now);
        company(firm, "Delta Filial Ltda", "55666777000262", now);
    }

    private void user(String firm, String login, String profile, String access, String cpf, Timestamp now) {
        String id = UUID.randomUUID().toString();
        String doc = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CPF')", doc, now, cpf);
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login, name, email, password)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, ?, ?, ?, ?)", id, now, profile, firm, doc, login, "Pessoa " + login,
                login + "@exemplo.test", encoder.encode("SenhaDeTeste2026"));
        if (access != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, access);
        }
    }

    private void company(String firm, String name, String cnpj, Timestamp now) {
        String doc = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", doc, now, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf) VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE')",
                UUID.randomUUID().toString(), now, firm, doc, name);
    }
}
