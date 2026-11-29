package db.migration;

/**
 * CT-e pela SEFAZ (spec 2026-11-29-cte-pela-sefaz, CTD-RN-04, 11, 17): uma linha por empresa com o NSU próprio do
 * CTeDistribuicaoDFe (independente de {@code sefaz_dist_control}, a NF-e), a espera da SEFAZ ({@code next_query_at}),
 * a reserva entre instâncias ({@code lease_owner}/{@code lease_until}) e os contadores da última rodada. Instantes em
 * UTC. Nenhuma coluna de texto livre (sem {@code last_detail}, CTD-RN-24). Tabela nova e pequena (uma linha por
 * empresa): a versão anterior da aplicação, rodando junto, não a conhece.
 */
public class V91_14__SefazCteDistControl extends TableMigration {

    public V91_14__SefazCteDistControl() {
        super("sefaz_cte_dist_control");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("ult_nsu", "varchar(15) not null default '000000000000000'");
        column("max_nsu", "varchar(15)");
        column("next_query_at", "datetime(6)");
        column("lease_owner", "varchar(60)");
        column("lease_until", "datetime(6)");
        column("last_run_at", "datetime(6)");
        column("last_status", "varchar(20)");
        column("last_new_documents", "int");
        column("last_known_documents", "int");
        column("last_events", "int");
        column("last_unsupported", "int");
        column("last_not_participant", "int");
        column("last_parse_errors", "int");
        column("last_nsu_jumped", "bit not null default 0");
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_sefaz_cte_dist_control_company", "company_id");
        index("idx_sefaz_cte_dist_next", "next_query_at", "lease_until");
        foreignKey("fk_sefaz_cte_dist_control_company", "company_id", "companies");
    }
}
