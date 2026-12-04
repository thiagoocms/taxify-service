package db.migration;

/**
 * A duração das sessões do e-Fisco medida pela extensão (pedido do Tony de 2026-12-03): uma linha por sessão, com os
 * instantes (início, primeira e última requisição com sucesso, fim detectado), o motivo do fim (lista fechada), as
 * requisições com sucesso e os intervalos ociosos. Sem dado de cliente nem segredo de sessão (nem {@code id_sessao}, nem
 * cookie, nem URL). Retenção de 180 dias (expurgo pela rotina leve do coletor). Tabela nova: segura com a versão anterior.
 */
public class V91_78__StatePortalSessionTelemetry extends TableMigration {

    public V91_78__StatePortalSessionTelemetry() {
        super("state_portal_session_telemetry");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("user_id", "varchar(36)");
        column("collection_run_id", "varchar(36)");
        column("started_at", "datetime(3) not null");
        column("first_ok_at", "datetime(3)");
        column("last_ok_at", "datetime(3)");
        column("ended_detected_at", "datetime(3)");
        column("end_reason", "varchar(30)");
        column("requests_ok", "int not null default 0");
        column("max_idle_gap_s", "int");
        column("idle_before_end_s", "int");
        column("created_date", "datetime(6) not null");

        index("idx_state_portal_session_firm_started", "accounting_firm_id", "started_at");
        index("idx_state_portal_session_created", "created_date");
        foreignKey("fk_state_portal_session_firm", "accounting_firm_id", "accounting_firms");
    }
}
