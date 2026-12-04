package db.migration;

/**
 * PES-RN-22: as empresas do escritório que a lista "Empresas sob Responsabilidade" do e-Fisco traz vinculadas ao
 * contador. Guarda só o casamento com {@code companies}; o CNPJ de quem não está no Taxify nunca é gravado.
 */
public class V91_72__StatePortalLinkedCompanies extends TableMigration {

    public V91_72__StatePortalLinkedCompanies() {
        super("state_portal_linked_companies");
        lockWaitSeconds(5);

        column("accounting_firm_id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("read_at", "datetime(6) not null");

        primaryKey("accounting_firm_id", "company_id");
        foreignKey("fk_state_portal_linked_companies_company", "company_id", "companies");
    }
}
