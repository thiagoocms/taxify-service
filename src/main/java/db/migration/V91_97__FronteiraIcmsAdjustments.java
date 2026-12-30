package db.migration;

/**
 * Fronteira PE: "Ajustar ICMS" - the ICMS the fiscal sets by hand for one note (item_number 0) or one item of a note, in
 * one period, with the reason. One row per active target; undoing deletes the row (the trail stays in the events table).
 * New and small table: nothing existing changes, and the previous version of the application does not know it.
 */
public class V91_97__FronteiraIcmsAdjustments extends TableMigration {

    public V91_97__FronteiraIcmsAdjustments() {
        super("fronteira_icms_adjustments");

        column("id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("period", "char(7) not null");
        column("document_id", "varchar(36) not null");
        column("item_number", "int not null default 0");
        column("mode", "varchar(10) not null");
        column("adjusted_value", "decimal(15,2) not null");
        column("calculated_value", "decimal(15,2)");
        column("reason", "varchar(500) not null");
        column("version", "bigint not null default 0");
        column("created_by_name", "varchar(150)");
        column("modified_by_name", "varchar(150)");
        column("deleted", "bit not null");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_fia_target", "company_id", "period", "document_id", "item_number");
        foreignKey("fk_fia_company", "company_id", "companies");
    }
}
