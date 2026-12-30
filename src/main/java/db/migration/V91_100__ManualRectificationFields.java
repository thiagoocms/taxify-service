package db.migration;

/**
 * The active manual corrections of a note (spec 2026-12-30-retificacao-unitaria-nota, section 7): one row per
 * (note, item, field); undoing a field deletes its row (the trail stays in the events table). The unique key serves the
 * read by note and the second barrier against two writers; the index by company serves the conference's one query.
 */
public class V91_100__ManualRectificationFields extends TableMigration {

    public V91_100__ManualRectificationFields() {
        super("fiscal_document_manual_rect_fields");

        column("id", "varchar(36) not null");
        column("document_id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("item_number", "int not null");
        column("product_code", "varchar(60)");
        column("field", "varchar(20) not null");
        column("issued_value", "varchar(20)");
        column("manual_value", "varchar(20) not null");
        column("reason", "varchar(500) not null");
        column("rule_ack_rule_id", "varchar(36)");
        column("rule_ack_modified_at", "datetime(6)");
        column("modified_by_name", "varchar(150)");
        column("deleted", "bit not null");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_fdmrf_target", "document_id", "item_number", "field");
        index("ix_fdmrf_company", "company_id");
        foreignKey("fk_fdmrf_company", "company_id", "companies");
    }
}
