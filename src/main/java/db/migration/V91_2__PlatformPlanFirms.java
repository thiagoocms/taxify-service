package db.migration;

/**
 * The firms a PRIVATE Taxify plan is offered to (CC-RN-01): the plan appears only in their showcase. The console
 * replaces the whole list at once.
 */
public class V91_2__PlatformPlanFirms extends TableMigration {

    public V91_2__PlatformPlanFirms() {
        super("platform_plan_firms");

        column("platform_plan_id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        primaryKey("platform_plan_id", "accounting_firm_id");

        index("idx_platform_plan_firms_firm", "accounting_firm_id");
        foreignKey("fk_platform_plan_firms_plan", "platform_plan_id", "platform_plans");
        foreignKey("fk_platform_plan_firms_firm", "accounting_firm_id", "accounting_firms");
    }
}
