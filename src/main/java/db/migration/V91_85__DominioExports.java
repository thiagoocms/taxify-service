package db.migration;

/**
 * Exportação das entradas para o Domínio (spec 2026-12-07, DOM-RN-25): o histórico de cada exportação concluída - quem,
 * quando, empresa, período, nomes dos filtros ativos, contagens e o SHA-256 do TXT. Nunca o arquivo, nem chave ou CNPJ
 * de fornecedor. Tabela nova e vazia: segura com a versão anterior da aplicação rodando junto.
 */
public class V91_85__DominioExports extends TableMigration {

    public V91_85__DominioExports() {
        super("dominio_exports");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("user_id", "varchar(36)");
        column("user_name", "varchar(150)");
        column("created_date", "datetime(6) not null");
        column("period_start", "date not null");
        column("period_end", "date not null");
        column("active_filters", "varchar(500)");
        column("exported_notes", "int not null");
        column("exported_items", "int not null");
        column("excluded_notes", "int not null");
        column("excluded_by_reason", "varchar(1000)");
        column("include_divergent", "bit not null");
        column("file_sha256", "char(64) not null");

        index("idx_dominio_exports_company_created", "company_id", "created_date");
        foreignKey("fk_dominio_exports_firm", "accounting_firm_id", "accounting_firms");
        foreignKey("fk_dominio_exports_company", "company_id", "companies");
    }
}
