package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;

/**
 * Apuração da carteira e tela de retenções (perf/retencoes-apuracao): two secondary indexes on {@code fiscal_documents}.
 * <ul>
 *   <li>{@code idx_fd_company_issue_cover} (company_id, issue_date, document_type, direction, status, deleted,
 *       review_status): every grouped read of the assessment - the 13 months of item values, IBS/CBS, notes issued,
 *       first sale, months with NFC-e, entries to review - reads the documents' side from the index alone (a range per
 *       company and period), instead of a full scan of the table or of every NFC-e of every firm;</li>
 *   <li>{@code idx_fd_company_type_competence} (company_id, document_type, nfse_competence): the NFS-e of a competence
 *       (retentions), instead of every NFS-e of every firm.</li>
 * </ul>
 *
 * <p>Same online DDL as V78: {@code ALGORITHM=INPLACE, LOCK=NONE} (MySQL 5.7 and 8.x accept it for a secondary index;
 * reads and writes go on during the build) and a short {@code lock_wait_timeout} ({@value #LOCK_WAIT_SECONDS} s) only
 * during the ALTER, given back afterwards. Online DDL refused or the metadata lock not obtained: no index (never a table
 * copy), the warning with the statement to run by hand, and the screens keep working - only slower. An index already
 * there under the same name or the same columns is accepted as is. Nothing is written to the rows: an old version of
 * the application running alongside is not affected.
 */
public class V91_17__AssessmentRetentionIndexes extends BaseJavaMigration {

    private static final Logger log = LoggerFactory.getLogger(V91_17__AssessmentRetentionIndexes.class);
    static final int LOCK_WAIT_SECONDS = 10;

    static final List<OnlineIndexes.Index> INDEXES = List.of(
            new OnlineIndexes.Index("fiscal_documents", "idx_fd_company_issue_cover",
                    List.of("company_id", "issue_date", "document_type", "direction", "status", "deleted", "review_status")),
            new OnlineIndexes.Index("fiscal_documents", "idx_fd_company_type_competence",
                    List.of("company_id", "document_type", "nfse_competence")));

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        for (OnlineIndexes.Index index : INDEXES) {
            OnlineIndexes.ensure(jdbc, index, LOCK_WAIT_SECONDS, log, "assessment.index.not.created");
        }
    }
}
