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
 * The catalog row of the feature {@code taxify.fiscal.month-closing-board} (spec 2026-11-30-fechamento-mes-etapas-4-a-6,
 * FM-RN-18), so the platform console can release the month closing per firm. It starts in {@code DEVELOPMENT} (only the
 * platform admin) and its ceiling {@code TAXIFY_MONTH_CLOSING_ENABLED} is {@code false} by default: nothing changes in
 * production until Tony turns both on.
 *
 * <p>Idempotent like {@link V91_19__FeatureFlagSeed}: the insert is {@code ... WHERE NOT EXISTS}; the revision moves
 * only when the row was really created (so the running instances reload their photo of the catalog).
 */
public class V91_31__MonthClosingFeatureSeed extends BaseJavaMigration {

    static final String KEY = "taxify.fiscal.month-closing-board";
    static final String SPEC_REF = "docs/specs/2026-11-30-fechamento-mes-etapas-4-a-6.md";
    static final String REASON = "Semente da funcionalidade Fechamento do mês (spec 2026-11-30-fechamento-mes-etapas-4-a-6).";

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
                UUID.randomUUID().toString(), KEY, "Fechamento do mês",
                "Painel do fechamento: obrigações do mês por empresa, prazos, situação e a ficha com os valores para digitar.",
                SPEC_REF, at, KEY);
        jdbc.update("INSERT INTO feature_flag_events (id, feature_flag_id, event_type, before_value, after_value, reason,"
                        + " actor_user_id, actor_login, actor_owner, created_date)"
                        + " SELECT ?, f.id, 'SEEDED', NULL, ?, ?, NULL, 'system', 0, ? FROM feature_flags f"
                        + " WHERE f.flag_key = ? AND NOT EXISTS (SELECT 1 FROM feature_flag_events e"
                        + " WHERE e.feature_flag_id = f.id AND e.event_type = 'SEEDED')",
                UUID.randomUUID().toString(), "{\"stage\":\"DEVELOPMENT\",\"killSwitch\":false}", REASON, at, KEY);
        if (created > 0) {
            jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1, updated_at = ? WHERE id = 1", at);
        }
    }
}
