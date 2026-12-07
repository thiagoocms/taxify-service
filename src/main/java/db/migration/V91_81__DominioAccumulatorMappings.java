package db.migration;

/**
 * Exportação das entradas para o Domínio (spec 2026-12-07, DOM-RN-28/29): o acumulador do Domínio de cada CFOP de
 * entrada, no escritório ({@code company_id} nulo) ou na empresa (prevalece). Tabela nova e vazia: segura com a versão
 * anterior da aplicação rodando junto. {@code scope_key} é o id da empresa ou o literal {@code FIRM} (o MySQL não impede
 * duplicidade com NULL no UNIQUE); {@code deleted_marker} é vazio enquanto o registro vale e recebe o id na exclusão
 * lógica, para permitir recriar o mesmo CFOP.
 */
public class V91_81__DominioAccumulatorMappings extends TableMigration {

    public V91_81__DominioAccumulatorMappings() {
        super("dominio_accumulator_mappings");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("company_id", "varchar(36)");
        column("scope_key", "varchar(36) not null");
        column("entry_cfop", "char(4) not null");
        column("accumulator_code", "varchar(10) not null");
        column("deleted_marker", "varchar(36) not null default ''");
        column("deleted", "bit not null");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_dominio_accumulator_scope_cfop", "accounting_firm_id", "scope_key", "entry_cfop", "deleted_marker");
        index("idx_dominio_accumulator_firm_company", "accounting_firm_id", "company_id");
        foreignKey("fk_dominio_accumulator_firm", "accounting_firm_id", "accounting_firms");
        foreignKey("fk_dominio_accumulator_company", "company_id", "companies");
    }
}
