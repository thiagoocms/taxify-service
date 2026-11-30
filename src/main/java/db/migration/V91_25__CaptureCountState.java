package db.migration;

/**
 * Painel da captura, completude, 2: when {@code fiscal_document_day_counts} was last built ({@code built_at}, the audit clock
 * of the notes' {@code last_modified_date}) and last rebuilt in full ({@code full_at}). One row ({@code name = 'main'}).
 * New and empty: without a row the panel counts live.
 */
public class V91_25__CaptureCountState extends TableMigration {

    public V91_25__CaptureCountState() {
        super("capture_count_state");
        lockWaitSeconds(5);

        column("name", "varchar(20) not null");
        column("built_at", "datetime(6) not null");
        column("full_at", "datetime(6)");
        primaryKey("name");
    }
}
