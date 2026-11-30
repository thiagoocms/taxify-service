package db.migration;

/**
 * Fechamento do mês, F1 (FM-RN-03): the firm's exception for one company and obligation - {@code ALWAYS} (enters even
 * outside the filters) or {@code NEVER} - valid from a competence (first day of the month). No row = follows the
 * catalog's filters. New and empty.
 */
public class V91_29__CompanyObligationSettings extends TableMigration {

    public V91_29__CompanyObligationSettings() {
        super("company_obligation_settings");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("obligation_code", "varchar(40) not null");
        column("mode", "varchar(10) not null");
        column("from_competence", "date not null");
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_company_obligation_settings", "company_id", "obligation_code", "from_competence");
        index("idx_company_obligation_settings_firm", "accounting_firm_id");
        foreignKey("fk_company_obligation_settings_company", "company_id", "companies");
    }
}
