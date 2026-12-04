package db.migration;

/**
 * Fase 1b (6.5 a 6.7): as execuções do coletor no navegador do Fiscal - só contagens e códigos. Uma ativa por escritório:
 * {@code active_firm_id} é preenchido só enquanto a execução está ativa e tem chave única, o que garante uma execução por
 * escritório mesmo com duas instâncias.
 */
public class V91_74__StatePortalCollectionRuns extends TableMigration {

    public V91_74__StatePortalCollectionRuns() {
        super("state_portal_collection_runs");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("active_firm_id", "varchar(36)");
        column("user_id", "varchar(36) not null");
        column("extension_version", "varchar(20)");
        column("phase", "varchar(20) not null");
        column("mode", "varchar(20) not null");
        column("run_type", "varchar(20) not null");
        column("status", "varchar(20) not null");
        column("stop_reason", "varchar(30)");
        column("http_status", "int");
        column("requests", "int not null default 0");
        column("granted", "int not null default 0");
        // the day (Recife) of the last block granted and how much of the run's quota was granted on it: the finish gives
        // the unused quota back to that day, never to the day the run ends (a run across midnight)
        column("quota_day", "date");
        column("quota_day_granted", "int not null default 0");
        column("captchas", "int not null default 0");
        column("queries", "int not null default 0");
        column("pages", "int not null default 0");
        column("downloads", "int not null default 0");
        column("skipped_too_many", "int not null default 0");
        column("days_done", "int not null default 0");
        column("zips_accepted", "int not null default 0");
        column("import_failures", "int not null default 0");
        column("import_totals", "varchar(1000)");
        column("plan_items", "text");
        column("started_at", "datetime(6) not null");
        column("heartbeat_at", "datetime(6) not null");
        column("finished_at", "datetime(6)");

        index("idx_state_portal_runs_firm_status_heartbeat", "accounting_firm_id", "status", "heartbeat_at");
        index("idx_state_portal_runs_firm_started", "accounting_firm_id", "started_at");
        unique("uk_state_portal_runs_active_firm", "active_firm_id");
        foreignKey("fk_state_portal_runs_firm", "accounting_firm_id", "accounting_firms");
    }
}
