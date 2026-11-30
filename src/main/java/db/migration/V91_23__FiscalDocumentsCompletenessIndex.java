package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;

/**
 * Painel da captura, completude (spec 2026-11-30, CMP-RN-12): {@code idx_fd_company_type_issue_role} on
 * {@code fiscal_documents (company_id, document_type, issue_date, company_role, deleted)}. It covers the grouped count of
 * the notes of a company by type, issue date and role, so the panel counts for the whole portfolio without reading the
 * rows of the table.
 *
 * <p>Same online DDL as V91_17 ({@link OnlineIndexes}): {@code ALGORITHM=INPLACE, LOCK=NONE} with a short
 * {@code lock_wait_timeout} only during the ALTER; refused or not obtained: no index (never a table copy), the warning
 * with the statement to run by hand, and the panel keeps working, only slower. Idempotent. Nothing is written to the
 * rows: an old version of the application running alongside is not affected.
 */
public class V91_23__FiscalDocumentsCompletenessIndex extends BaseJavaMigration {

    private static final Logger log = LoggerFactory.getLogger(V91_23__FiscalDocumentsCompletenessIndex.class);
    static final int LOCK_WAIT_SECONDS = 10;

    static final List<OnlineIndexes.Index> INDEXES = List.of(
            new OnlineIndexes.Index("fiscal_documents", "idx_fd_company_type_issue_role",
                    List.of("company_id", "document_type", "issue_date", "company_role", "deleted")));

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        for (OnlineIndexes.Index index : INDEXES) {
            OnlineIndexes.ensure(jdbc, index, LOCK_WAIT_SECONDS, log, "capture.completeness.index.not.created");
        }
    }
}
