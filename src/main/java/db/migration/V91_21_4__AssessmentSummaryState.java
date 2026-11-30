package db.migration;

/**
 * Resumo mensal da Apuração, 5: the heartbeat of the application that keeps the summary ({@code MonthlySummaryWatch}).
 * One row ({@code name = 'heartbeat'}), refreshed every minute while a version with the change tracking runs. On the
 * way up, the notes written after the last heartbeat (by a version without the tracking - a rollback - or while
 * nothing tracked them) put their companies to rebuild in full before the summary is read again. New and empty.
 */
public class V91_21_4__AssessmentSummaryState extends TableMigration {

    public V91_21_4__AssessmentSummaryState() {
        super("assessment_summary_state");
        lockWaitSeconds(5);

        column("name", "varchar(20) not null");
        column("beat_at", "datetime(6) not null");
        primaryKey("name");
    }
}
