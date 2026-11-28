package db.migration;

/**
 * NSU-RN-34: the outcome of the re-read of each CT-e copied without the parser, so it leaves the sweep (no re-read at
 * every boot and every day): {@code REPARSED}, {@code WITHOUT_FILE}, {@code UNREADABLE} or {@code FAILED}.
 * {@code kept_legacy_direction}: the copied CT-e kept the direction of the old model (D-03, role RECIPIENT) and so stays
 * with {@code metadata_version = 0}. A small table of its own: {@code fiscal_documents} gets no column (section 7). No
 * foreign key on purpose: a document deleted by hand or purged never fails on its outcome (an orphan row is harmless).
 */
public class V90_6__CteReparseStatus extends TableMigration {

    public V90_6__CteReparseStatus() {
        super("cte_reparse_status");

        column("document_id", "varchar(36) not null");
        column("outcome", "varchar(20) not null");
        column("kept_legacy_direction", "bit not null default 0");
        column("reparsed_at", "datetime(6) not null");
        primaryKey("document_id");
    }
}
