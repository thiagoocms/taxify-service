package db.migration;

/**
 * Fechamento do mês, F1 (FM-RN-06): only the user's marking is stored - done, not applicable - with the version of the
 * catalog entry and the due date seen at that moment (snapshot). The unique key
 * {@code (company_id, obligation_code, competence)} (the code, never a catalog version, so a new version keeps the marking; {@code obligation_type_id} is only the snapshot of the version seen) keeps one marking per obligation and month, also with two
 * instances writing at once; {@code version} is the optimistic lock (FM-RN-08). New and empty.
 */
public class V91_30__CompanyObligations extends TableMigration {

    public V91_30__CompanyObligations() {
        super("company_obligations");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("obligation_code", "varchar(40) not null");
        column("obligation_type_id", "varchar(36) not null");
        column("obligation_version", "int not null");
        column("competence", "date not null");
        column("due_date", "date");
        column("status", "varchar(15) not null");
        column("amount", "decimal(19,2)");
        column("done_at", "date");
        column("notes", "varchar(500)");
        column("version", "bigint not null default 0");
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_company_obligations", "company_id", "obligation_code", "competence");
        index("idx_company_obligations_firm_competence_status", "accounting_firm_id", "competence", "status");
        foreignKey("fk_company_obligations_company", "company_id", "companies");
        foreignKey("fk_company_obligations_type", "obligation_type_id", "obligation_types");
    }
}
