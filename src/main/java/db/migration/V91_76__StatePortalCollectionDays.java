package db.migration;

/**
 * PES-RN-21: o cursor da coleta por empresa, modelo e dia (PENDING, DONE, TOO_MANY_RESULTS), a granularidade que
 * funcionou e quantas notas o portal listou. Cerca de 4.300 linhas na carga inicial e 60 por dia depois.
 */
public class V91_76__StatePortalCollectionDays extends TableMigration {

    public V91_76__StatePortalCollectionDays() {
        super("state_portal_collection_days");
        lockWaitSeconds(5);

        column("company_id", "varchar(36) not null");
        column("model", "char(2) not null");
        column("day", "date not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("status", "varchar(20) not null");
        column("granularity", "varchar(10)");
        column("listed", "int");
        column("run_id", "varchar(36)");
        column("updated_at", "datetime(6) not null");

        primaryKey("company_id", "model", "day");
        index("idx_state_portal_days_firm_status_day", "accounting_firm_id", "status", "day");
        foreignKey("fk_state_portal_days_company", "company_id", "companies");
    }
}
