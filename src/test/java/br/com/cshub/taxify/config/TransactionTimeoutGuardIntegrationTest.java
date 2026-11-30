package br.com.cshub.taxify.config;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The guarantee under the capture panel's day counters (CMP-RN-12): with them on, no transaction outlives the timeout - the one
 * that saved a note at T0 can not commit it after T0 + margin. Here the timeout is 2 s: a transaction that persisted an entity and
 * then waited 3 s does not commit it (the wait stands for a SIEG call inside a sync transaction), and a quick one does.
 * Only against a local MySQL (DB_HOST=localhost). Fictitious data.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {
        "taxify.capture-panel.completeness-counters-enabled=true",
        "taxify.capture-panel.completeness-counters-tx-timeout-seconds=2",
        "taxify.capture-panel.completeness-counters-margin-minutes=1"
})
class TransactionTimeoutGuardIntegrationTest {

    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbc;

    private final String name = "Escritorio Timeout " + UUID.randomUUID();

    @BeforeEach
    void onlyLocal() {
        String connection = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null
                && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")), "only local");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM accounting_firms WHERE name = ?", name);
    }

    private int saved() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM accounting_firms WHERE name = ?", Integer.class, name);
    }

    private void persist() {
        AccountingFirm firm = new AccountingFirm();
        firm.setName(name);
        entityManager.persist(firm);
    }

    @Test
    void aTransactionLongerThanTheTimeoutNeverCommitsWhatItSaved() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        assertThat(template.getTimeout()).as("the default of the manager applies").isEqualTo(TransactionTemplate.TIMEOUT_DEFAULT);

        template.executeWithoutResult(status -> persist());
        assertThat(saved()).isEqualTo(1);
        jdbc.update("DELETE FROM accounting_firms WHERE name = ?", name);

        assertThatThrownBy(() -> template.executeWithoutResult(status -> {
            persist();
            try {
                Thread.sleep(3_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        })).isInstanceOf(RuntimeException.class);
        assertThat(saved()).as("rolled back, not committed late").isZero();
    }

    @Test
    void theApplicationRefusesAMarginThatIsNotLargerThanTheTimeout() {
        CapturePanelProperties properties = new CapturePanelProperties();
        properties.setCompletenessCountersEnabled(true);
        properties.setCompletenessCountersMarginMinutes(20);
        properties.setCompletenessCountersTxTimeoutSeconds(1200);
        assertThatThrownBy(() -> new TransactionTimeoutGuard(properties, transactionManager).apply())
                .isInstanceOf(IllegalStateException.class);
        properties.setCompletenessCountersMarginMinutes(30);
        new TransactionTimeoutGuard(properties, transactionManager).apply();
        // the unit above only checks; put the test's own timeout back
        properties.setCompletenessCountersTxTimeoutSeconds(2);
        new TransactionTimeoutGuard(properties, transactionManager).apply();
    }
}
