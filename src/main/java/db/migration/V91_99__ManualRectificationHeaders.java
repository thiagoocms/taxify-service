package db.migration;

/**
 * Manual rectification of a note (spec 2026-12-30-retificacao-unitaria-nota, MR-RN-14 and 30): one row per note that ever
 * had a manual correction - the version of the manual state (the optimistic lock of the three routes) and the
 * fingerprint of the corrections of the last assembled version. New and small table: nothing existing changes, and the
 * previous version of the application does not know it.
 */
public class V91_99__ManualRectificationHeaders extends TableMigration {

    public V91_99__ManualRectificationHeaders() {
        super("fiscal_document_manual_rects");

        column("document_id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("version", "bigint not null default 0");
        column("fingerprint", "char(64)");
        column("last_modified_by", "varchar(150)");
        column("last_modified_date", "datetime(6)");
        column("last_modified_by_name", "varchar(150)");

        primaryKey("document_id");
        index("ix_fdmr_company", "company_id");
        foreignKey("fk_fdmr_company", "company_id", "companies");
    }
}
