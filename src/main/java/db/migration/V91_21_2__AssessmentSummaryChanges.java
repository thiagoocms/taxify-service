package db.migration;

/**
 * Resumo mensal da Apuração, 3 de 4: a (company, month) whose notes changed after its summary was built, written in the
 * same transaction as the notes ({@code MonthlySummaryChangeTracker}); {@code period = 1000-01-01} = the whole
 * company. Append-only: the rebuild deletes exactly the ids it read, so the writers never wait on a row another
 * transaction holds. New and empty; see V91_21.
 */
public class V91_21_2__AssessmentSummaryChanges extends TableMigration {

    public V91_21_2__AssessmentSummaryChanges() {
        super("assessment_summary_changes");
        lockWaitSeconds(5);

        column("id", "bigint not null auto_increment");
        column("company_id", "varchar(36) not null");
        column("period", "date not null");
        column("created_at", "datetime(6) not null");
        index("idx_asc_company_period", "company_id", "period");
    }
}
