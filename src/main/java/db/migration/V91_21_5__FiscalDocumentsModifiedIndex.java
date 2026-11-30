package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;

/**
 * Resumo mensal da Apuração, 6: {@code idx_fd_last_modified_company} (last_modified_date, company_id) on
 * {@code fiscal_documents} - the companies with notes written since the summary's last heartbeat come from the index
 * alone, on each start of the application ({@code MonthlySummaryWatch}), instead of a scan of the table.
 *
 * <p>Same online DDL as V91_20 ({@link OnlineIndexes}): {@code ALGORITHM=INPLACE, LOCK=NONE}, {@code lock_wait_timeout}
 * of {@value #LOCK_WAIT_SECONDS} s only during the ALTER; refused or lock not obtained, no index and the warning
 * {@code assessment.summary.index.not.created} with the statement to run by hand (the check still works, scanning).
 * Nothing is written to the rows; an old version running alongside is not affected.
 */
public class V91_21_5__FiscalDocumentsModifiedIndex extends BaseJavaMigration {

    private static final Logger log = LoggerFactory.getLogger(V91_21_5__FiscalDocumentsModifiedIndex.class);
    static final int LOCK_WAIT_SECONDS = 10;

    static final OnlineIndexes.Index INDEX = new OnlineIndexes.Index("fiscal_documents", "idx_fd_last_modified_company",
            List.of("last_modified_date", "company_id"));

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        OnlineIndexes.ensure(jdbc, INDEX, LOCK_WAIT_SECONDS, log, "assessment.summary.index.not.created");
    }
}
