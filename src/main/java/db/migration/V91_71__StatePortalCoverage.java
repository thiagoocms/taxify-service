package db.migration;

/**
 * PES-RN-13: a cobertura das saídas importadas do portal por empresa e modelo ("importado até"), atualizada por upsert
 * atômico com GREATEST/LEAST na mesma transação de cada lote. Tabela nova e pequena (uma linha por empresa e modelo).
 */
public class V91_71__StatePortalCoverage extends TableMigration {

    public V91_71__StatePortalCoverage() {
        super("state_portal_coverage");
        lockWaitSeconds(5);

        column("company_id", "varchar(36) not null");
        column("model", "char(2) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("provider_key", "varchar(30) not null");
        column("covered_from", "date");
        column("covered_until", "date");
        column("last_import_at", "datetime(6)");
        column("documents", "int not null default 0");

        primaryKey("company_id", "model");
        index("idx_state_portal_coverage_firm_until", "accounting_firm_id", "covered_until");
        foreignKey("fk_state_portal_coverage_company", "company_id", "companies");
    }
}
