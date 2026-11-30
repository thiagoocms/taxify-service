package db.migration;

/**
 * Resumo mensal da Apuração, 4 de 4: the companies whose summary was built in full at least once (the backfill after the
 * deploy, or created by the application - no note yet). A company missing here is read from the notes. New and empty;
 * see V91_21.
 */
public class V91_21_3__AssessmentSummaryCompanies extends TableMigration {

    public V91_21_3__AssessmentSummaryCompanies() {
        super("assessment_summary_companies");
        lockWaitSeconds(5);

        column("company_id", "varchar(36) not null");
        column("built_at", "datetime(6) not null");
        primaryKey("company_id");
    }
}
