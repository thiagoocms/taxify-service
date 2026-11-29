package br.com.cshub.taxify.common;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;

import static org.assertj.core.api.Assertions.assertThat;

/** The routines' error line: code, state and constraint, never the values the message quotes. */
class SqlErrorsTest {

    private static final String KEY = "26261112222333000181550010000000011123456700";

    @Test
    void aDuplicateKeyGivesTheCodeTheStateAndTheConstraintWithoutTheValue() {
        SQLIntegrityConstraintViolationException sql = new SQLIntegrityConstraintViolationException(
                "Duplicate entry 'empresa-" + KEY + "' for key 'fiscal_documents.uk_fiscal_documents_company_key'", "23000", 1062);
        String line = SqlErrors.describe(new DataIntegrityViolationException("could not execute statement", sql));

        assertThat(line).isEqualTo("DataIntegrityViolationException[sqlCode=1062 sqlState=23000"
                + " constraint=fiscal_documents.uk_fiscal_documents_company_key]");
        assertThat(line).doesNotContain(KEY).doesNotContain("11222333000181");
    }

    @Test
    void aForeignKeyGivesItsName() {
        SQLIntegrityConstraintViolationException sql = new SQLIntegrityConstraintViolationException(
                "Cannot add or update a child row: a foreign key constraint fails (`db`.`fiscal_document_references`, CONSTRAINT"
                        + " `fk_fdr_document` FOREIGN KEY (`document_id`) REFERENCES `fiscal_documents` (`id`))", "23000", 1452);
        assertThat(SqlErrors.describe(new RuntimeException(sql))).contains("sqlCode=1452", "constraint=fk_fdr_document");
    }

    @Test
    void aLockWaitOrADeadlockIsTransient() {
        assertThat(SqlErrors.isLockWait(new CannotAcquireLockException("x"))).isTrue();
        assertThat(SqlErrors.isLockWait(new RuntimeException(new SQLException("Lock wait timeout exceeded", "HY000", 1205)))).isTrue();
        assertThat(SqlErrors.isLockWait(new RuntimeException(new SQLException("Deadlock found", "40001", 1213)))).isTrue();
        assertThat(SqlErrors.isLockWait(new DataIntegrityViolationException("dup",
                new SQLIntegrityConstraintViolationException("Duplicate", "23000", 1062)))).isFalse();
        assertThat(SqlErrors.isLockWait(new IllegalStateException())).isFalse();
    }

    @Test
    void withoutSqlItIsTheClass() {
        assertThat(SqlErrors.describe(new IllegalStateException("texto com " + KEY))).isEqualTo("IllegalStateException");
    }
}
