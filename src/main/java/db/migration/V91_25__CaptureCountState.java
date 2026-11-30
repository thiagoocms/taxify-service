package db.migration;

/**
 * Painel da captura, completude, 2: when {@code fiscal_document_day_counts} was last built ({@code built_at}, in the JVM's zone). One row
 * ({@code name = 'main'}). New and empty: without a row (or with an old one) the panel counts live.
 */
public class V91_25__CaptureCountState extends TableMigration {

    public V91_25__CaptureCountState() {
        super("capture_count_state");
        lockWaitSeconds(5);

        column("name", "varchar(20) not null");
        column("built_at", "datetime(6) not null");
        primaryKey("name");
    }
}
