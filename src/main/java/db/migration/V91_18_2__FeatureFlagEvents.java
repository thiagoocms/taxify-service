package db.migration;

/**
 * The trail of the feature catalog (ROM-RN-11): type, before and after (JSON), the reason, who (user id, login, whether
 * they were the platform owner) and when (Recife). Never updated nor deleted by the application. {@code before_value} and
 * {@code after_value} are {@code text}: a firm list change keeps the ids that came in and went out (up to 500 of each,
 * past the 4000 characters of a varchar).
 */
public class V91_18_2__FeatureFlagEvents extends TableMigration {

    public V91_18_2__FeatureFlagEvents() {
        super("feature_flag_events");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("feature_flag_id", "varchar(36) not null");
        column("event_type", "varchar(20) not null");
        column("before_value", "text");
        column("after_value", "text");
        column("reason", "varchar(500) not null");
        column("actor_user_id", "varchar(36)");
        column("actor_login", "varchar(50) not null");
        column("actor_owner", "bit not null default 0");
        column("created_date", "datetime(6) not null");

        index("idx_feature_flag_events_flag_created", "feature_flag_id", "created_date");
        foreignKey("fk_feature_flag_events_flag", "feature_flag_id", "feature_flags");
    }
}
