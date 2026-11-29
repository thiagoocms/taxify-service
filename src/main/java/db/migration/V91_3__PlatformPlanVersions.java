package db.migration;

/**
 * The versions of a Taxify plan (CC-RN-01, CC-RN-01b, CC-RN-01c): price, limits and modules - everything that goes to
 * the contract. DRAFT is editable; PUBLISHED and SUPERSEDED never change again. {@code number} is sequential per plan.
 * <ul>
 *   <li>{@code published_plan_id} = the plan's id while the version is PUBLISHED, null otherwise; {@code draft_plan_id}
 *       the same for DRAFT. Their unique keys keep at most one published and one draft version per plan, also with two
 *       instances publishing or creating at the same time (the same pattern as {@code capture_priority_requests.open_key},
 *       V77, kept by the application; MySQL 5.7 and 8.4 alike).</li>
 *   <li>Amounts {@code decimal(15,2)}; the annual discount {@code decimal(5,2)} (0 to 100); limits null = unlimited.</li>
 * </ul>
 */
public class V91_3__PlatformPlanVersions extends TableMigration {

    public V91_3__PlatformPlanVersions() {
        super("platform_plan_versions");

        column("id", "varchar(36) not null");
        column("platform_plan_id", "varchar(36) not null");
        column("number", "int not null");
        column("status", "varchar(12) not null");
        column("price_status", "varchar(12) not null");
        column("pricing_model", "varchar(24) not null");
        column("monthly_amount", "decimal(15,2)");
        column("annual_enabled", "bit not null default 0");
        column("annual_discount_percent", "decimal(5,2)");
        column("max_companies", "int");
        column("max_users", "int");
        column("published_at", "datetime(6)");
        column("published_by", "varchar(50)");
        column("superseded_at", "datetime(6)");
        column("published_plan_id", "varchar(36)");
        column("draft_plan_id", "varchar(36)");
        column("deleted", "bit not null");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_platform_plan_versions_number", "platform_plan_id", "number");
        unique("uk_platform_plan_versions_published", "published_plan_id");
        unique("uk_platform_plan_versions_draft", "draft_plan_id");
        foreignKey("fk_platform_plan_versions_plan", "platform_plan_id", "platform_plans");
    }
}
