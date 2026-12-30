package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * The catalog row of {@code taxify.invoices.manual-rectification} (spec 2026-12-30-retificacao-unitaria-nota, section 8),
 * so the platform console releases it per firm. Starts in {@code DEVELOPMENT} and its ceiling
 * ({@code TAXIFY_MANUAL_RECTIFICATION_ENABLED}) is off by default: nothing changes in production until Tony turns it on.
 * Idempotent like {@link V91_77__StatePortalFeatureSeed}.
 */
public class V91_102__ManualRectificationFeatureSeed extends BaseJavaMigration {

    public static final String KEY = "taxify.invoices.manual-rectification";
    static final String SPEC_REF = "docs/specs/2026-12-30-retificacao-unitaria-nota.md";

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        seed(jdbc, LocalDateTime.now(ZoneId.of("America/Recife")).truncatedTo(ChronoUnit.MICROS));
    }

    /** Public for the tests that put the catalog back as the seeds left it. */
    public static void seed(JdbcTemplate jdbc, LocalDateTime now) {
        Timestamp at = Timestamp.valueOf(now);
        int created = jdbc.update("INSERT INTO feature_flags (id, application, flag_key, name, description, spec_ref, stage,"
                        + " kill_switch, requires_owner, version, created_by, created_date)"
                        + " SELECT ?, 'taxify', ?, ?, ?, ?, 'DEVELOPMENT', 0, 1, 0, 'system', ? FROM DUAL"
                        + " WHERE NOT EXISTS (SELECT 1 FROM feature_flags WHERE flag_key = ?)",
                UUID.randomUUID().toString(), KEY, "Retificação unitária da nota",
                "O analista corrige os códigos de um item direto na nota, com motivo e trilha por campo.", SPEC_REF, at, KEY);
        jdbc.update("INSERT INTO feature_flag_events (id, feature_flag_id, event_type, before_value, after_value, reason,"
                        + " actor_user_id, actor_login, actor_owner, created_date)"
                        + " SELECT ?, f.id, 'SEEDED', NULL, ?, ?, NULL, 'system', 0, ? FROM feature_flags f"
                        + " WHERE f.flag_key = ? AND NOT EXISTS (SELECT 1 FROM feature_flag_events e"
                        + " WHERE e.feature_flag_id = f.id AND e.event_type = 'SEEDED')",
                UUID.randomUUID().toString(), "{\"stage\":\"DEVELOPMENT\",\"killSwitch\":false}",
                "Semente da funcionalidade (spec 2026-12-30-retificacao-unitaria-nota).", at, KEY);
        if (created > 0) {
            jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1, updated_at = ? WHERE id = 1", Timestamp.valueOf(now));
        }
    }
}
