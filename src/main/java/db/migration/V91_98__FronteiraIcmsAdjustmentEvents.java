package db.migration;

/**
 * Fronteira PE: the trail of "Ajustar ICMS" - one row for every create, change and undo of an adjustment (who, when, from
 * what value to what, why). Insert only: rows are never changed or deleted, so there is no foreign key to the adjustment
 * (undoing it deletes its row and the trail must stay).
 */
public class V91_98__FronteiraIcmsAdjustmentEvents extends TableMigration {

    public V91_98__FronteiraIcmsAdjustmentEvents() {
        super("fronteira_icms_adjustment_events");

        column("id", "varchar(36) not null");
        column("adjustment_id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("period", "char(7) not null");
        column("document_id", "varchar(36) not null");
        column("item_number", "int not null default 0");
        column("action", "varchar(10) not null");
        column("mode", "varchar(10) not null");
        column("calculated_value", "decimal(15,2)");
        column("adjusted_value", "decimal(15,2)");
        column("previous_adjusted_value", "decimal(15,2)");
        column("reason", "varchar(500) not null");
        column("user_id", "varchar(36)");
        column("user_name", "varchar(150)");
        column("created_at", "datetime(6) not null");

        index("ix_fiae_doc", "company_id", "period", "document_id", "created_at");
        foreignKey("fk_fiae_company", "company_id", "companies");
    }
}
