package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;

/**
 * Captura das saídas por UF (spec 2026-12-04, PES-RN-14), incident of 04/12: {@code idx_fd_outbound} on
 * {@code fiscal_documents (company_id, document_type, company_role, direction, deleted, issue_date)} - the equality
 * filters of the coverage's outgoing notes ({@code StatePortalCompanyRepository#outbound}: company, NF-e/NFC-e, ISSUER,
 * OUTBOUND, not deleted) and the 90-day range last, so the {@code MAX(issue_date)} and the 56-day count are read from
 * the index alone, never from the companies' whole history.
 *
 * <p>Same online DDL as V91_23 ({@link OnlineIndexes}): {@code ALGORITHM=INPLACE, LOCK=NONE} with a short
 * {@code lock_wait_timeout} only during the ALTER; refused or not obtained: no index (never a table copy), the warning
 * with the statement to run by hand, and the query runs without the hint ({@code FiscalDocumentReads#forceIndex}).
 * Idempotent. Nothing is written to the rows: an old version of the application running alongside is not affected.
 */
public class V91_80__FiscalDocumentsOutboundIndex extends BaseJavaMigration {

    private static final Logger log = LoggerFactory.getLogger(V91_80__FiscalDocumentsOutboundIndex.class);
    static final int LOCK_WAIT_SECONDS = 10;

    static final List<OnlineIndexes.Index> INDEXES = List.of(
            new OnlineIndexes.Index("fiscal_documents", "idx_fd_outbound",
                    List.of("company_id", "document_type", "company_role", "direction", "deleted", "issue_date")));

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        for (OnlineIndexes.Index index : INDEXES) {
            OnlineIndexes.ensure(jdbc, index, LOCK_WAIT_SECONDS, log, "stateportal.outbound.index.not.created");
        }
    }
}
