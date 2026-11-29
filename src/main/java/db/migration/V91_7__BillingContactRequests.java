package db.migration;

/**
 * Contracting requests (spec 2026-11-29, CC-RN-04): with the checkout off, the final button records who asked, for
 * which plan, version, cycle and quoted amount, and the firm's situation at the time. {@code open_firm_id} = the firm's
 * id while the request is OPEN and null once HANDLED: its unique key keeps one open request per firm, also with two
 * instances at once (the pattern of V77, kept by the application). No foreign key to users on purpose: the request
 * outlives a removed user. A new table: safe with the previous version of the application running alongside.
 */
public class V91_7__BillingContactRequests extends TableMigration {

    public V91_7__BillingContactRequests() {
        super("billing_contact_requests");

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("user_id", "varchar(36) not null");
        column("platform_plan_id", "varchar(36)");
        column("plan_version_id", "varchar(36)");
        column("quoted_amount", "decimal(15,2)");
        column("cycle", "varchar(10)");
        column("firm_status", "varchar(24) not null");
        column("status", "varchar(10) not null");
        column("open_firm_id", "varchar(36)");
        column("requested_at", "datetime(6) not null");
        column("handled_by", "varchar(50)");
        column("handled_at", "datetime(6)");
        column("note", "varchar(300)");
        column("deleted", "bit not null");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_billing_contact_requests_open_firm", "open_firm_id");
        index("idx_billing_contact_requests_status_requested", "status", "requested_at");
        index("idx_billing_contact_requests_firm", "accounting_firm_id");
        foreignKey("fk_billing_contact_requests_firm", "accounting_firm_id", "accounting_firms");
        foreignKey("fk_billing_contact_requests_plan", "platform_plan_id", "platform_plans");
        foreignKey("fk_billing_contact_requests_version", "plan_version_id", "platform_plan_versions");
    }
}
