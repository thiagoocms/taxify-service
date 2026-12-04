package db.migration;

/**
 * PES-RN-22: a última leitura da lista de vinculadas por escritório (situação, código, contagens) e a reserva entre
 * instâncias ({@code lease_owner}/{@code lease_until}, UTC). Só o código do erro, nunca o texto do portal.
 */
public class V91_73__StatePortalLinkedSync extends TableMigration {

    public V91_73__StatePortalLinkedSync() {
        super("state_portal_linked_sync");
        lockWaitSeconds(5);

        column("accounting_firm_id", "varchar(36) not null");
        column("read_at", "datetime(6)");
        column("attempted_at", "datetime(6)");
        column("status", "varchar(20)");
        column("last_error_code", "varchar(40)");
        column("matched_count", "int not null default 0");
        column("unmatched_count", "int not null default 0");
        column("lease_owner", "varchar(64)");
        column("lease_until", "datetime(3)");

        primaryKey("accounting_firm_id");
        foreignKey("fk_state_portal_linked_sync_firm", "accounting_firm_id", "accounting_firms");
    }
}
