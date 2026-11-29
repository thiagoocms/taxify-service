package db.migration;

/**
 * The firms of a feature's pilot (ROM-RN-02, ROM-RN-13): kept in every stage, used only in {@code PILOT} and
 * {@code BETA}. The console replaces the whole list (at most 500 firms); a soft-deleted firm stays here but is never
 * shown nor evaluated.
 */
public class V91_17_1__FeatureFlagFirms extends TableMigration {

    public V91_17_1__FeatureFlagFirms() {
        super("feature_flag_firms");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("feature_flag_id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");

        unique("uk_feature_flag_firms_flag_firm", "feature_flag_id", "accounting_firm_id");
        index("idx_feature_flag_firms_firm", "accounting_firm_id");
        foreignKey("fk_feature_flag_firms_flag", "feature_flag_id", "feature_flags");
        foreignKey("fk_feature_flag_firms_firm", "accounting_firm_id", "accounting_firms");
    }
}
