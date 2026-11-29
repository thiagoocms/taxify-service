package db.migration;

/**
 * The tiers of a TIERED_BY_COMPANIES version (CC-RN-01b): the amount of the whole tier the count of companies falls
 * into. {@code to_companies} null = no ceiling (only the last one). The primary key (version, from_companies) is the
 * unique of the spec: one tier per starting count.
 */
public class V91_4__PlatformPlanVersionTiers extends TableMigration {

    public V91_4__PlatformPlanVersionTiers() {
        super("platform_plan_version_tiers");

        column("plan_version_id", "varchar(36) not null");
        column("from_companies", "int not null");
        column("to_companies", "int");
        column("monthly_amount", "decimal(15,2) not null");
        primaryKey("plan_version_id", "from_companies");

        foreignKey("fk_platform_plan_version_tiers_version", "plan_version_id", "platform_plan_versions");
    }
}
