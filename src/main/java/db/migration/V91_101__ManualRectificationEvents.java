package db.migration;

/**
 * The trail of the manual rectification, per field (spec 2026-12-30-retificacao-unitaria-nota, MR-RN-31): insert only, so
 * no foreign key to the active fields (undoing a field deletes its row and the trail must stay).
 */
public class V91_101__ManualRectificationEvents extends TableMigration {

    public V91_101__ManualRectificationEvents() {
        super("fiscal_document_manual_rect_events");

        column("id", "varchar(36) not null");
        column("document_id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("item_number", "int not null");
        column("product_code", "varchar(60)");
        column("field", "varchar(20) not null");
        column("action", "varchar(20) not null");
        column("issued_value", "varchar(20)");
        column("before_value", "varchar(20)");
        column("after_value", "varchar(20)");
        column("rule_value", "varchar(20)");
        column("reason", "varchar(500) not null");
        column("rule_updated", "bit not null");
        column("user_id", "varchar(36)");
        column("user_name", "varchar(150)");
        column("created_at", "datetime(6) not null");

        index("ix_fdmre_doc", "document_id", "created_at");
        foreignKey("fk_fdmre_company", "company_id", "companies");
    }
}
