package db.migration;

/**
 * Captura das saídas por UF (spec 2026-12-04-captura-saidas-por-uf, PES-RN-12): uma linha por importação de ZIP do
 * portal estadual - escritório, usuário, horário, quantidade de arquivos e as contagens em JSON. Nunca nome de arquivo,
 * chave, CNPJ ou valor. {@code collection_run_id}: a execução do coletor que enviou (6.9), quando houver. Tabela nova e
 * vazia: segura com a versão anterior rodando junto.
 */
public class V91_70__StatePortalImports extends TableMigration {

    public V91_70__StatePortalImports() {
        super("state_portal_imports");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("user_id", "varchar(36)");
        column("provider_key", "varchar(30) not null");
        column("files", "int not null default 0");
        column("totals", "varchar(1000)");
        column("collection_run_id", "varchar(36)");
        column("created_date", "datetime(6) not null");

        index("idx_state_portal_imports_firm_created", "accounting_firm_id", "created_date");
        foreignKey("fk_state_portal_imports_firm", "accounting_firm_id", "accounting_firms");
    }
}
