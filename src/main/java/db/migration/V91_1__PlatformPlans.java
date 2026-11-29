package db.migration;

/**
 * The Taxify plan catalog (spec 2026-11-29, CC-RN-01): the plan the CS Hub sells to the firms, edited in the platform
 * console. {@code code} is unique and immutable; name, description, order, visibility and {@code active} are editable,
 * each change going to {@code platform_plan_events}. Born empty: no seed (P-CC-15). A new table, so safe with the
 * previous version of the application running alongside.
 */
public class V91_1__PlatformPlans extends TableMigration {

    public V91_1__PlatformPlans() {
        super("platform_plans");

        column("id", "varchar(36) not null");
        column("code", "varchar(40) not null");
        column("name", "varchar(150) not null");
        column("description", "varchar(1000)");
        column("display_order", "int not null default 0");
        column("visibility", "varchar(10) not null");
        column("active", "bit not null default 1");
        column("deleted", "bit not null");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_platform_plans_code", "code");
        index("idx_platform_plans_active_order", "active", "display_order");
    }
}
