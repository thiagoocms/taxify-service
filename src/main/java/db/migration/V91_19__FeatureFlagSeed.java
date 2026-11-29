package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * The seed of the feature catalog (spec 2026-11-29-rollout-funcionalidades-mvp, section 5.1): the four features of the
 * MVP, their {@code SEEDED} event (author {@code system}) and the revision row ({@code revision = 1}). Changes nothing
 * in production: with {@code TAXIFY_FEATURE_FLAGS_ENABLED=false} (the default) only the ceilings count, as today; the
 * menus start in {@code GENERAL} (on for everyone, as today) and the calculator and the stock credit in
 * {@code DEVELOPMENT} (their ceilings are {@code false} at the EC2).
 *
 * <p>Idempotent: every insert is {@code INSERT ... SELECT ... WHERE NOT EXISTS}, so running it again (or over rows written
 * by hand) duplicates nothing and changes no row that is already there.
 */
public class V91_19__FeatureFlagSeed extends BaseJavaMigration {

    static final String SEED_REASON = "Semente do catálogo de funcionalidades (spec 2026-11-29-rollout-funcionalidades-mvp).";

    record Seed(String key, String name, String description, String specRef, String stage, boolean requiresOwner) {
    }

    static final List<Seed> SEEDS = List.of(
            new Seed("taxify.reform.ibs-cbs-calculator", "Calculadora de IBS/CBS",
                    "Simula o IBS e a CBS de uma operação, com a memória de cálculo. Não grava nada.",
                    "docs/specs/2026-11-28-calculadora-ibs-cbs.md", "DEVELOPMENT", true),
            new Seed("taxify.reform.stock-credit", "Crédito presumido de CBS sobre o estoque",
                    "Levantamento do crédito presumido de CBS sobre o estoque e a rotina diária de cálculo.",
                    "docs/specs/2026-11-27-credito-estoque-cbs-levantamento.md", "DEVELOPMENT", true),
            new Seed("taxify.menu.nfce", "Menu NFC-e", "Item NFC-e no menu de documentos fiscais.",
                    "docs/specs/2026-11-27-captura-nfce-cte.md", "GENERAL", false),
            new Seed("taxify.menu.cte", "Menu CT-e", "Item CT-e no menu de documentos fiscais.",
                    "docs/specs/2026-11-27-captura-nfce-cte.md", "GENERAL", false));

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        seed(jdbc, LocalDateTime.now(ZoneId.of("America/Recife")).truncatedTo(ChronoUnit.MICROS));
    }

    /** Public for the tests that put the catalog back as the seed left it. */
    public static void seed(JdbcTemplate jdbc, LocalDateTime now) {
        Timestamp at = Timestamp.valueOf(now);
        for (Seed seed : SEEDS) {
            jdbc.update("INSERT INTO feature_flags (id, application, flag_key, name, description, spec_ref, stage, kill_switch,"
                            + " requires_owner, version, created_by, created_date)"
                            + " SELECT ?, 'taxify', ?, ?, ?, ?, ?, 0, ?, 0, 'system', ? FROM DUAL"
                            + " WHERE NOT EXISTS (SELECT 1 FROM feature_flags WHERE flag_key = ?)",
                    UUID.randomUUID().toString(), seed.key(), seed.name(), seed.description(), seed.specRef(), seed.stage(),
                    seed.requiresOwner(), at, seed.key());
            jdbc.update("INSERT INTO feature_flag_events (id, feature_flag_id, event_type, before_value, after_value, reason,"
                            + " actor_user_id, actor_login, actor_owner, created_date)"
                            + " SELECT ?, f.id, 'SEEDED', NULL, ?, ?, NULL, 'system', 0, ? FROM feature_flags f"
                            + " WHERE f.flag_key = ? AND NOT EXISTS (SELECT 1 FROM feature_flag_events e"
                            + " WHERE e.feature_flag_id = f.id AND e.event_type = 'SEEDED')",
                    UUID.randomUUID().toString(), "{\"stage\":\"" + seed.stage() + "\",\"killSwitch\":false}", SEED_REASON, at,
                    seed.key());
        }
        jdbc.update("INSERT INTO feature_flag_revision (id, revision, updated_at) SELECT 1, 1, ? FROM DUAL"
                + " WHERE NOT EXISTS (SELECT 1 FROM feature_flag_revision WHERE id = 1)", at);
    }

    /** The seed's stage of each key (the tests put the rows back). */
    public static String seedStage(String key) {
        return SEEDS.stream().filter(seed -> seed.key().equals(key)).map(Seed::stage).findFirst().orElse(null);
    }
}
