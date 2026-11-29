package db.migration;

/**
 * The catalog's revision counter (ROM-RN-08): one row ({@code id = 1}), incremented in the same transaction as every
 * console change. Each instance reads only this counter every {@code TAXIFY_FEATURE_FLAGS_REFRESH_SECONDS} and reloads
 * its in-memory snapshot when it moved.
 */
public class V91_17_3__FeatureFlagRevision extends TableMigration {

    public V91_17_3__FeatureFlagRevision() {
        super("feature_flag_revision");
        lockWaitSeconds(5);

        column("id", "tinyint not null");
        column("revision", "bigint not null default 0");
        column("updated_at", "datetime(6) not null");
    }
}
