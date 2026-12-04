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
 * The catalog rows of {@code taxify.capture.state-portal-import} and {@code taxify.capture.state-portal-collector}
 * (spec 2026-12-04-captura-saidas-por-uf, PES-RN-03 and 16), so the platform console releases them per firm (the test
 * only at CS Hub). Both start in {@code DEVELOPMENT} and their ceilings are off by default: nothing changes in production
 * until Tony turns them on. Idempotent like {@link V91_31__MonthClosingFeatureSeed}.
 */
public class V91_77__StatePortalFeatureSeed extends BaseJavaMigration {

    public static final String IMPORT_KEY = "taxify.capture.state-portal-import";
    public static final String COLLECTOR_KEY = "taxify.capture.state-portal-collector";
    static final String SPEC_REF = "docs/specs/2026-12-04-captura-saidas-por-uf.md";

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        seed(jdbc, LocalDateTime.now(ZoneId.of("America/Recife")).truncatedTo(ChronoUnit.MICROS));
    }

    /** Public for the tests that put the catalog back as the seeds left it. */
    public static void seed(JdbcTemplate jdbc, LocalDateTime now) {
        int created = seedOne(jdbc, now, IMPORT_KEY, "Importação das saídas do portal estadual",
                "NF-e e NFC-e de saída importadas dos ZIPs do portal estadual (e-Fisco de PE), com a cobertura por empresa.");
        created += seedOne(jdbc, now, COLLECTOR_KEY, "Coleta das saídas no e-Fisco pelo navegador",
                "A extensão do Chrome coleta as saídas de PE na sessão do Fiscal (o captcha é sempre do Fiscal).");
        if (created > 0) {
            jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1, updated_at = ? WHERE id = 1",
                    Timestamp.valueOf(now));
        }
    }

    private static int seedOne(JdbcTemplate jdbc, LocalDateTime now, String key, String name, String description) {
        Timestamp at = Timestamp.valueOf(now);
        int created = jdbc.update("INSERT INTO feature_flags (id, application, flag_key, name, description, spec_ref, stage,"
                        + " kill_switch, requires_owner, version, created_by, created_date)"
                        + " SELECT ?, 'taxify', ?, ?, ?, ?, 'DEVELOPMENT', 0, 1, 0, 'system', ? FROM DUAL"
                        + " WHERE NOT EXISTS (SELECT 1 FROM feature_flags WHERE flag_key = ?)",
                UUID.randomUUID().toString(), key, name, description, SPEC_REF, at, key);
        jdbc.update("INSERT INTO feature_flag_events (id, feature_flag_id, event_type, before_value, after_value, reason,"
                        + " actor_user_id, actor_login, actor_owner, created_date)"
                        + " SELECT ?, f.id, 'SEEDED', NULL, ?, ?, NULL, 'system', 0, ? FROM feature_flags f"
                        + " WHERE f.flag_key = ? AND NOT EXISTS (SELECT 1 FROM feature_flag_events e"
                        + " WHERE e.feature_flag_id = f.id AND e.event_type = 'SEEDED')",
                UUID.randomUUID().toString(), "{\"stage\":\"DEVELOPMENT\",\"killSwitch\":false}",
                "Semente da funcionalidade (spec 2026-12-04-captura-saidas-por-uf).", at, key);
        return created;
    }
}
