package db.migration;

/**
 * PES-RN-19: a cota diária de requisições ao e-Fisco por escritório (dia de Recife), reservada em blocos por UPDATE
 * condicional - atômico entre instâncias, nunca acima do teto.
 */
public class V91_75__StatePortalCollectorDaily extends TableMigration {

    public V91_75__StatePortalCollectorDaily() {
        super("state_portal_collector_daily");
        lockWaitSeconds(5);

        column("accounting_firm_id", "varchar(36) not null");
        column("day", "date not null");
        column("requests", "int not null default 0");

        primaryKey("accounting_firm_id", "day");
    }
}
