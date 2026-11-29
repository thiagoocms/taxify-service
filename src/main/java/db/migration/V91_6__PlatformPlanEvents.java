package db.migration;

/**
 * The trail of the Taxify plan catalog (CC-RN-01e): every action with before and after (JSON), who did it (login), the
 * reason (required to publish) and when (Recife). {@code version_number} is kept with the event so the history needs no
 * join. Never updated nor deleted by the application.
 */
public class V91_6__PlatformPlanEvents extends TableMigration {

    public V91_6__PlatformPlanEvents() {
        super("platform_plan_events");

        column("id", "varchar(36) not null");
        column("platform_plan_id", "varchar(36) not null");
        column("plan_version_id", "varchar(36)");
        column("version_number", "int");
        column("type", "varchar(30) not null");
        column("before_json", "text");
        column("after_json", "text");
        column("reason", "varchar(500)");
        column("actor", "varchar(50) not null");
        column("created_date", "datetime(6) not null");

        index("idx_platform_plan_events_plan_created", "platform_plan_id", "created_date");
        foreignKey("fk_platform_plan_events_plan", "platform_plan_id", "platform_plans");
    }
}
