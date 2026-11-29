package db.migration;

/**
 * The feature catalog of the platform console (spec 2026-11-29-rollout-funcionalidades-mvp, ROM-RN-01, ROM-RN-02): one
 * row per feature declared in the code ({@code FeatureDefinition}), seeded by V91_18. The console changes only
 * {@code stage}, {@code kill_switch} and the firm list; {@code version} is the optimistic counter of ROM-RN-08. The fail
 * value and the ceiling stay in the code. No {@code deleted}: a feature that is gone goes to {@code DEPRECATED}.
 *
 * <p>New and small tables (V91_17 to V91_17_3): the previous version of the application, running alongside, doesn't
 * know them. No other table changes.
 */
public class V91_17__FeatureFlags extends TableMigration {

    public V91_17__FeatureFlags() {
        super("feature_flags");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("application", "varchar(30) not null");
        column("flag_key", "varchar(100) not null");
        column("name", "varchar(120) not null");
        column("description", "varchar(500) not null");
        column("spec_ref", "varchar(200)");
        column("stage", "varchar(15) not null");
        column("kill_switch", "bit not null default 0");
        column("requires_owner", "bit not null default 0");
        column("version", "bigint not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_feature_flags_key", "flag_key");
    }
}
