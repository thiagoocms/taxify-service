package db.migration;

/**
 * Painel da captura, completude, 3: the companies whose day counters could not be rebuilt in the last run ({@code CaptureDocumentCountMaintenance}).
 * The maintenance tries them again on every run and the panel counts them live meanwhile - one company that keeps failing never
 * holds the state of the others back. New and empty.
 */
public class V91_26__CaptureCountStale extends TableMigration {

    public V91_26__CaptureCountStale() {
        super("capture_count_stale");
        lockWaitSeconds(5);

        column("company_id", "varchar(36) not null");
        column("failed_at", "datetime(6) not null");
        primaryKey("company_id");
    }
}
