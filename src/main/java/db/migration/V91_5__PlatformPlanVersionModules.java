package db.migration;

/** The modules a version includes (CC-RN-01a): codes of the closed enum {@code PlanFeature}, kind MODULE. */
public class V91_5__PlatformPlanVersionModules extends TableMigration {

    public V91_5__PlatformPlanVersionModules() {
        super("platform_plan_version_modules");

        column("plan_version_id", "varchar(36) not null");
        column("module", "varchar(40) not null");
        primaryKey("plan_version_id", "module");

        foreignKey("fk_platform_plan_version_modules_version", "plan_version_id", "platform_plan_versions");
    }
}
