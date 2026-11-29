package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

    record Index(String table, String name, List<String> columns) {
    }

    static final List<Index> INDEXES = List.of(
            new Index("fiscal_documents", "idx_fd_company_issue_cover",
                    List.of("company_id", "issue_date", "document_type", "direction", "status", "deleted", "review_status")),
            new Index("fiscal_documents", "idx_fd_company_type_competence",
                    List.of("company_id", "document_type", "nfse_competence")));

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        for (Index index : INDEXES) {
            ensure(jdbc, index);
        }
    }

    private void ensure(JdbcTemplate jdbc, Index index) {
        Integer tables = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"
                + " AND table_name = ?", Integer.class, index.table());
        if (tables == null || tables == 0) {
            log.warn("Index {} skipped: table {} missing", index.name(), index.table());
            return;
        }
        Map<String, List<String>> existing = new LinkedHashMap<>();
        List<String> columns = new ArrayList<>();
        jdbc.query("SELECT index_name, column_name FROM information_schema.statistics WHERE table_schema = DATABASE()"
                        + " AND table_name = ? ORDER BY index_name, seq_in_index",
                row -> {
                    // column_name is NULL for a functional index part (MySQL 8.0.13+): never one of ours
                    String column = row.getString(2);
                    existing.computeIfAbsent(row.getString(1), key -> new ArrayList<>())
                            .add(column == null ? "(expression)" : column.toLowerCase(Locale.ROOT));
                }, index.table());
        jdbc.query("SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ?",
                row -> {
                    columns.add(row.getString(1).toLowerCase(Locale.ROOT));
                }, index.table());
        if (existing.containsKey(index.name()) || existing.containsValue(index.columns())) {
            log.info("Index {} already on {}", index.name(), index.table());
            return;
        }
        if (!columns.containsAll(index.columns())) {
            log.warn("Index {} skipped: a column of {} is missing on {}", index.name(), index.columns(), index.table());
            return;
        }
        long started = System.currentTimeMillis();
        Integer previousLockWait = jdbc.queryForObject("SELECT @@SESSION.lock_wait_timeout", Integer.class);
        try {
            jdbc.execute("SET SESSION lock_wait_timeout = " + LOCK_WAIT_SECONDS);
            jdbc.execute("ALTER TABLE " + index.table() + " ADD INDEX " + index.name() + " ("
                    + String.join(", ", index.columns()) + "), ALGORITHM=INPLACE, LOCK=NONE");
            log.info("Created index {} on {} online in {} ms", index.name(), index.table(), System.currentTimeMillis() - started);
        } catch (DataAccessException e) {
            log.warn("assessment.index.not.created index={} table={}: online DDL refused or metadata lock not obtained in {} s"
                            + " - create it by hand off hours: ALTER TABLE {} ADD INDEX {} ({}), ALGORITHM=INPLACE, LOCK=NONE ({})",
                    index.name(), index.table(), LOCK_WAIT_SECONDS, index.table(), index.name(),
                    String.join(", ", index.columns()), e.getMostSpecificCause().getClass().getSimpleName());
        } finally {
            if (previousLockWait != null) {
                jdbc.execute("SET SESSION lock_wait_timeout = " + previousLockWait);
            }
        }
    }
}
