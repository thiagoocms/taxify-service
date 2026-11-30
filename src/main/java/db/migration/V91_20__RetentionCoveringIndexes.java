package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;

/**
 * Tela de retenções (perf/retencoes-2): two covering indexes on {@code fiscal_documents} for the first step of the
 * retentions' read - the keys of the notes with a retention come from the index alone, and only those notes are read
 * by primary key. Before, every NFS-e of the competence and every NF-e/NFC-e of the month of the portfolio was read
 * whole (wide rows, scattered by the UUID key) only to test the retention columns; with a buffer pool smaller than the
 * table each of those reads came from disk.
 * <ul>
 *   <li>{@code idx_fd_nfse_retention_cover} (company_id, document_type, nfse_competence, deleted, status, iss_withheld,
 *       nfse_pis_cofins_withheld, withheld_irrf_amount, withheld_csll_amount, withheld_inss_amount);</li>
 *   <li>{@code idx_fd_goods_retention_cover} (company_id, document_type, issue_date, deleted, status, company_role,
 *       withheld_pis_amount, withheld_cofins_amount, withheld_csll_amount, withheld_irrf_amount, withheld_inss_amount,
 *       icms_st_amount).</li>
 * </ul>
 *
 * <p>Same online DDL as V91_17 ({@link OnlineIndexes}): {@code ALGORITHM=INPLACE, LOCK=NONE}, {@code lock_wait_timeout}
 * of {@value #LOCK_WAIT_SECONDS} s only during the ALTER; refused or lock not obtained, no index and the warning
 * {@code retention.index.not.created} with the statement to run by hand. Nothing is written to the rows: an old version
 * of the application running alongside is not affected (it reads the same table, the indexes only add paths).
 */
public class V91_20__RetentionCoveringIndexes extends BaseJavaMigration {

    private static final Logger log = LoggerFactory.getLogger(V91_20__RetentionCoveringIndexes.class);
    static final int LOCK_WAIT_SECONDS = 10;

    static final List<OnlineIndexes.Index> INDEXES = List.of(
            new OnlineIndexes.Index("fiscal_documents", "idx_fd_nfse_retention_cover",
                    List.of("company_id", "document_type", "nfse_competence", "deleted", "status", "iss_withheld",
                            "nfse_pis_cofins_withheld", "withheld_irrf_amount", "withheld_csll_amount", "withheld_inss_amount")),
            new OnlineIndexes.Index("fiscal_documents", "idx_fd_goods_retention_cover",
                    List.of("company_id", "document_type", "issue_date", "deleted", "status", "company_role",
                            "withheld_pis_amount", "withheld_cofins_amount", "withheld_csll_amount", "withheld_irrf_amount",
                            "withheld_inss_amount", "icms_st_amount")));

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        for (OnlineIndexes.Index index : INDEXES) {
            OnlineIndexes.ensure(jdbc, index, LOCK_WAIT_SECONDS, log, "retention.index.not.created");
        }
    }
}
